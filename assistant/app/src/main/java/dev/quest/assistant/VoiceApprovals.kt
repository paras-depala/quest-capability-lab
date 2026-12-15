package dev.quest.assistant

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.media.AudioManager
import android.media.ToneGenerator
import android.content.pm.PackageManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import java.util.concurrent.atomic.AtomicBoolean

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
    private val speech = OfflineSpeech(activity)
    private var cue:ToneGenerator?=null
    private var destroyed=false
    private var serial=0L
    private data class Pending(val dialog:AlertDialog,val prompt:String,val valid:()->Boolean,
        val stop:()->Unit,val timing:DecisionTiming,val markSpoken:()->Unit,val display:(String)->Unit,var lastProblem:String="",var attempts:Int=0,var listenGeneration:Long=0,var shown:Boolean=false,var ready:Boolean=false,var armed:AtomicBoolean=AtomicBoolean(false))
    fun isActive()=current!=null
    private fun active(p:Pending)=!destroyed&&current===p&&(!p.shown||p.dialog.isShowing)&&foreground()&&
        permitted()&&p.valid()&&!p.timing.expired(SystemClock.elapsedRealtime())
    // Recognition is armed first. The actual onReadyForSpeech callback reveals
    // the approval. If the provider cannot start, show manual controls instead.
    fun show(dialog:AlertDialog,description:String,valid:()->Boolean={true},onStop:()->Unit={},speakFirst:Boolean=false,markSpoken:()->Unit={},display:(String)->Unit={}){
        if(!permitted()||!foreground()||destroyed||activity.checkSelfPermission(Manifest.permission.RECORD_AUDIO)!=PackageManager.PERMISSION_GRANTED){
            dialog.show();ownDialog(dialog);return
        }
        if(current!=null){dialog.show();ownDialog(dialog);report("Another voice decision is pending; use the buttons.");return}
        stopOtherAudio()
        val p=Pending(dialog,description.take(600),valid,onStop,DecisionTiming(SystemClock.elapsedRealtime()),markSpoken,display)
        current=p
        if(speakFirst){
            reveal(p)
            prompt(p)
        }else{
            state("Preparing approval microphone…")
            listen(p)
        }
        ui.postDelayed({if(current===p&&!p.shown){if(active(p))fail(p,"Local microphone startup timed out.")else end(p)}},8000L)
        fun expire(){
            if(current!==p)return
            val left=p.timing.remaining(SystemClock.elapsedRealtime())
            if(left>0)ui.postDelayed({expire()},left) else fail(p,"Voice approval timed out.")
        }
        expire()
    }
    private fun reveal(p:Pending){
        if(!p.shown&&active(p)){
            p.shown=true
            try{p.dialog.show();ownDialog(p.dialog)}catch(_:Exception){end(p)}
        }
    }
    private fun end(p:Pending){
        if(current!==p)return
        p.armed.set(false);current=null;serial++;stopRecognizer();speech.stop();cue?.release();cue=null
    }
    fun stopFor(dialog:AlertDialog?){val p=current;if(p!=null&&p.dialog===dialog)end(p)}
    fun stopAll(){current?.let{end(it)};stopRecognizer();speech.stop()}
    fun useManual(){current?.let{p->reveal(p);end(p)};state("Voice approval off")}
    fun destroy(){stopAll();destroyed=true;ui.removeCallbacksAndMessages(null);speech.shutdown()}
    private fun stopRecognizer(){
        current?.armed?.set(false)
        val old=recognizer;recognizer=null;old?.stop()
    }
    private fun indicate(p:Pending,message:String){
        if(current===p){p.display(message);state(message)}
    }
    private fun fail(p:Pending,message:String){
        if(current!==p)return
        reveal(p)
        p.display(message+" Use the buttons or ask again.")
        end(p);state("Manual approval required");report(message+" Use the visible buttons.")
    }
    private fun prompt(p:Pending){
        if(!active(p)){end(p);return}
        stopRecognizer();stopOtherAudio();speech.stop()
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
        indicate(p,"Wait for the tone. Say Stop everything to cancel.")
        speech.say(p.prompt+" After the tone, say Approve or Deny."){spoken->
            if(active(p)&&ticket==serial){
                if(spoken)beginListening() else fail(p,"Spoken approval prompt failed.")
            }
        }
        listenForStop()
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
                indicate(p,"Decision unclear. Please repeat after the tone.")
                ui.postDelayed({if(active(p)&&recognizer==null)listen(p)},250)
            }else fail(p,p.lastProblem+"No unambiguous voice decision was received.")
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
                                // Discard samples until the cue ends. Never carry
                                // speech from the prompt or a previous decision across.
                                cue?.release()
                                cue=runCatching{ToneGenerator(AudioManager.STREAM_MUSIC,50)}.getOrNull()
                                val sounded=runCatching{cue?.startTone(ToneGenerator.TONE_PROP_BEEP,120)==true}.getOrDefault(false)
                                ui.postDelayed({
                                    if(valid()&&focused()){
                                        p.timing.firstReady(SystemClock.elapsedRealtime())
                                        arm.set(true)
                                        HeadsetAcceptance.note(HeadsetAcceptance.Signal.APPROVAL_ARMED)
                                        indicate(p,p.lastProblem+"Listening for Approve or Deny · attempt "+p.attempts+" of 3")
                                    }else if(valid())fail(p,"Approval lost window focus.")
                                },if(sounded)150L else 0L)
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
                            p.lastProblem=when{
                                value==null -> "No words detected. "
                                value.noSpeech>.55f -> "Too little speech detected. "
                                value.confidence<.65f -> "Recognition uncertain. "
                                else -> "Decision words did not match. "
                            }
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
                                        end(p);p.markSpoken();p.dialog.getButton(AlertDialog.BUTTON_POSITIVE)?.performClick()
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
            stage={message->if(valid())indicate(p,message)})
        recognizer=capture
        capture.start()
        // Focus/permission changes disarm the approval microphone and stop it.
        fun watch(){
            if(!valid()){
                if(current===p&&p.listenGeneration==ticket){
                    if(p.timing.expired(SystemClock.elapsedRealtime()))fail(p,"Voice approval timed out.")
                    else {p.display("Voice approval ended. Check permissions and ask again.");end(p)}
                }
                return
            }
            if(arm.get()&&!focused()){fail(p,"Approval lost window focus.");return}
            ui.postDelayed({watch()},100L)
        }
        ui.postDelayed({watch()},100L)
    }
}
