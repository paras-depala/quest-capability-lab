package dev.quest.assistant

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.pm.PackageManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import java.util.concurrent.atomic.AtomicBoolean
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.util.Locale

/**
 * One explicit pending decision, foreground only. Separate from prompt dictation.
 * Fast visual approvals arm recognition before display; Repeat uses speech playback.
 * No recording, partial-result actions, open microphone between approvals or cloud
 * speech unless the user explicitly enabled the platform fallback this session.
 */
internal class VoiceApprovals(private val activity:Activity,
    private val foreground:()->Boolean,private val permitted:()->Boolean,
    private val systemFallback:()->Boolean,private val stopOtherAudio:()->Unit,
    private val report:(String)->Unit,private val state:(String)->Unit=report,
    private val ownDialog:(AlertDialog)->Unit={},private val onAbort:()->Unit={}){
    private val ui=Handler(Looper.getMainLooper())
    private var current:Pending?=null
    private var recognizer:QuietSpeechCapture?=null
    private var engine:TextToSpeech?=null
    private var ttsReady=false
    private var destroyed=false
    private var serial=0L
    private data class Pending(val dialog:AlertDialog,val prompt:String,val valid:()->Boolean,
        val stop:()->Unit,val deadline:Long,var attempts:Int=0,var listenGeneration:Long=0,var shown:Boolean=false,var ready:Boolean=false,var armed:AtomicBoolean=AtomicBoolean(false))
    fun isActive()=current!=null
    private fun active(p:Pending)=!destroyed&&current===p&&(!p.shown||p.dialog.isShowing)&&foreground()&&
        permitted()&&p.valid()&&SystemClock.elapsedRealtime()<p.deadline
    // Recognition is armed first. The actual onReadyForSpeech callback reveals
    // the approval. If the provider cannot start, show manual controls instead.
    fun show(dialog:AlertDialog,description:String,valid:()->Boolean={true},onStop:()->Unit={},speakFirst:Boolean=false){
        if(!permitted()||!foreground()||destroyed||activity.checkSelfPermission(Manifest.permission.RECORD_AUDIO)!=PackageManager.PERMISSION_GRANTED){
            dialog.show();ownDialog(dialog);return
        }
        if(current!=null){dialog.show();ownDialog(dialog);report("Another voice decision is pending; use the buttons.");return}
        stopOtherAudio()
        val p=Pending(dialog,description.take(600),valid,onStop,SystemClock.elapsedRealtime()+45_000L)
        current=p
        if(speakFirst){
            reveal(p)
            prompt(p)
        }else{
            state("Preparing approval microphone…")
            listen(p)
        }
        ui.postDelayed({if(current===p&&!p.shown){if(active(p))fail(p,"Local microphone startup timed out.")else end(p)}},8000L)
        ui.postDelayed({if(current===p){if(active(p))fail(p,"Voice approval timed out.")else end(p)}},45_000L)
    }
    private fun reveal(p:Pending){
        if(!p.shown&&active(p)){
            p.shown=true
            try{p.dialog.show();ownDialog(p.dialog)}catch(_:Exception){end(p)}
        }
    }
    private fun end(p:Pending){
        if(current!==p)return
        p.armed.set(false);current=null;serial++;stopRecognizer();runCatching{engine?.stop()}
    }
    fun stopFor(dialog:AlertDialog?){val p=current;if(p!=null&&p.dialog===dialog)end(p)}
    fun stopAll(){current?.let{end(it)};stopRecognizer();runCatching{engine?.stop()}}
    fun useManual(){current?.let{p->reveal(p);end(p)};state("Voice approval off")}
    fun destroy(){stopAll();destroyed=true;ui.removeCallbacksAndMessages(null);engine?.shutdown();engine=null;ttsReady=false}
    private fun stopRecognizer(){
        current?.armed?.set(false)
        val old=recognizer;recognizer=null;old?.stop()
    }
    private fun fail(p:Pending,message:String){if(current===p){reveal(p);end(p);state("Manual approval required");report(message+" Use the visible buttons.")}}
    private fun prompt(p:Pending){
        if(!active(p)){end(p);return}
        stopRecognizer();stopOtherAudio();runCatching{engine?.stop()}
        val ticket=++serial
        var playbackEnded=false
        fun beginListening(){
            if(current!==p||ticket!=serial||playbackEnded)return
            playbackEnded=true
            stopRecognizer()
            ui.postDelayed({
                if(active(p)&&ticket==serial)listen(p)
            },650)
        }
        fun listenForStop(){
            if(!active(p)||ticket!=serial||playbackEnded)return
            recognizer=QuietSpeechCapture(activity.applicationContext,
                ready={},
                result={value->
                    if(active(p)&&ticket==serial&&!playbackEnded){
                        if(p.dialog.window?.decorView?.hasWindowFocus()==true&&AbortWords.recognized(value)!=null){
                            end(p);p.stop();onAbort()
                        }else listenForStop()
                    }
                },
                failure={},interruptOnly=true,playback=true).also{it.start()}
        }
        fun speak(){
            if(!active(p)||ticket!=serial)return
            val t=engine ?: run{beginListening();return}
            val local=runCatching{t.voices?.firstOrNull{!it.isNetworkConnectionRequired&&it.locale.language==Locale.getDefault().language}
                ?:t.voices?.firstOrNull{!it.isNetworkConnectionRequired&&it.locale.language=="en"}}.getOrNull()
            if(local==null){
                fail(p,"No offline speech voice.");return
            }
            t.setVoice(local)
            val id="approval-"+ticket
            t.setOnUtteranceProgressListener(object:UtteranceProgressListener(){
                override fun onStart(utteranceId:String?){}
                override fun onDone(utteranceId:String?){if(utteranceId==id)ui.post{beginListening()}}
                @Deprecated("Legacy callback")
                override fun onError(utteranceId:String?){if(utteranceId==id)ui.post{if(current===p&&ticket==serial)fail(p,"Spoken approval prompt failed.")}}
            })
            state("Speaking the request — say Stop everything to cancel")
            if(t.speak("Action requested. "+p.prompt+" Say Approve or Deny when I'm done.",TextToSpeech.QUEUE_FLUSH,null,id)!=TextToSpeech.SUCCESS){
                fail(p,"Spoken approval prompt failed.")
            }else listenForStop()
        }
        if(ttsReady){speak();return}
        engine?.shutdown()
        engine=TextToSpeech(activity){code->ui.post{
            if(destroyed||ticket!=serial||current!==p)return@post
            ttsReady=code==TextToSpeech.SUCCESS
            if(ttsReady)speak() else fail(p,"Spoken approval prompt failed.")
        }}
        // If initialization or utterance completion hangs, the total timeout stops
        // the attempt; never start listening while playback might still be active.
    }
    private fun listen(p:Pending){
        if(!active(p)){end(p);return}
        if(p.attempts>=3){fail(p,"No unambiguous voice decision was received.");return}
        stopRecognizer();p.attempts++;p.ready=false
        val ticket=++p.listenGeneration
        val arm=AtomicBoolean(false);p.armed=arm
        fun valid()=active(p)&&p.listenGeneration==ticket
        fun focused()=p.dialog.window?.decorView?.hasWindowFocus()==true
        fun retry(){
            stopRecognizer()
            if(active(p)&&p.attempts<3){
                state("Decision unclear — please repeat")
                ui.postDelayed({if(active(p)&&recognizer==null)listen(p)},250)
            }else fail(p,"No unambiguous voice decision was received.")
        }
        val capture=QuietSpeechCapture(activity.applicationContext,
            ready={
                if(valid()){
                    p.ready=true;reveal(p)
                    if(valid()&&p.shown){
                        // Wait for actual dialog focus so no pre-prompt audio can authorize it.
                        fun armWhenFocused(){
                            if(!valid())return
                            if(focused()){
                                arm.set(true)
                                HeadsetAcceptance.note(HeadsetAcceptance.Signal.APPROVAL_ARMED)
                                state("Listening for Approve or Deny")
                            }
                            else ui.postDelayed({armWhenFocused()},50L)
                        }
                        armWhenFocused()
                    }
                }
            },
            result={value->
                if(valid()){
                    if(!p.ready||!p.shown||!arm.get()||!focused()){retry()}
                    else{
                        val decision=ApprovalWords.local(value)
                        if(decision==null){
                            val diagnostic=value?.let{"Heard: "+it.text.take(80)+" (recognition "+(it.confidence*100).toInt()+"%, no-speech "+(it.noSpeech*100).toInt()+"%). Say Approve or Deny."}
                                ?:"No clear decision recognized. Say Approve or Deny."
                            report(diagnostic);retry()
                        }
                        else{
                            stopRecognizer()
                            if(active(p)&&focused()){
                                when(decision){
                                    VoiceDecision.REPEAT->{p.attempts=0;prompt(p)}
                                    VoiceDecision.APPROVE->{
                                        HeadsetAcceptance.note(HeadsetAcceptance.Signal.APPROVAL_GRANTED)
                                        end(p);p.dialog.getButton(AlertDialog.BUTTON_POSITIVE)?.performClick()
                                    }
                                    VoiceDecision.DENY,VoiceDecision.CANCEL->{
                                        HeadsetAcceptance.note(HeadsetAcceptance.Signal.APPROVAL_DENIED)
                                        end(p);p.dialog.getButton(AlertDialog.BUTTON_NEGATIVE)?.performClick()
                                    }
                                    VoiceDecision.STOP->{end(p);p.stop();onAbort()}
                                }
                            }else end(p)
                        }
                    }
                }
            },
            failure={message->if(valid())fail(p,message)},
            approval=true,armed=arm,
            stage={message->if(valid())state(message)})
        recognizer=capture
        capture.start()
        // Focus/permission changes disarm the approval microphone and stop it.
        fun watch(){
            if(!valid()){if(current===p&&p.listenGeneration==ticket)end(p);return}
            if(arm.get()&&!focused()){fail(p,"Approval lost window focus.");return}
            ui.postDelayed({watch()},100L)
        }
        ui.postDelayed({watch()},100L)
    }
}
