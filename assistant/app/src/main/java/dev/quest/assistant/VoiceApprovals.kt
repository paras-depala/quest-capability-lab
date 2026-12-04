package dev.quest.assistant

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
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
    private val report:(String)->Unit){
    private val ui=Handler(Looper.getMainLooper())
    private var current:Pending?=null
    private var recognizer:SpeechRecognizer?=null
    private var engine:TextToSpeech?=null
    private var ttsReady=false
    private var destroyed=false
    private var serial=0L
    private data class Pending(val dialog:AlertDialog,val prompt:String,val valid:()->Boolean,
        val stop:()->Unit,val deadline:Long,var attempts:Int=0,var listenGeneration:Long=0,var shown:Boolean=false,var ready:Boolean=false)
    fun isActive()=current!=null
    private fun active(p:Pending)=!destroyed&&current===p&&(!p.shown||p.dialog.isShowing)&&foreground()&&
        permitted()&&p.valid()&&SystemClock.elapsedRealtime()<p.deadline
    // Recognition is armed first. The actual onReadyForSpeech callback reveals
    // the approval. If the provider cannot start, show manual controls instead.
    fun show(dialog:AlertDialog,description:String,valid:()->Boolean={true},onStop:()->Unit={}){
        if(!permitted()||!foreground()||destroyed||activity.checkSelfPermission(Manifest.permission.RECORD_AUDIO)!=PackageManager.PERMISSION_GRANTED){
            dialog.show();return
        }
        if(current!=null){dialog.show();report("Another voice decision is pending; use the buttons.");return}
        stopOtherAudio()
        val p=Pending(dialog,description.take(600),valid,onStop,SystemClock.elapsedRealtime()+45_000L)
        current=p;report("Preparing approval microphone…");listen(p)
        ui.postDelayed({if(current===p&&!p.shown){if(active(p))fail(p,"Microphone startup timed out.")else end(p)}},3000L)
        ui.postDelayed({if(current===p){if(active(p))fail(p,"Voice approval timed out.")else end(p)}},45_000L)
    }
    private fun reveal(p:Pending){
        if(!p.shown&&active(p)){
            p.shown=true
            try{p.dialog.show()}catch(_:Exception){end(p)}
        }
    }
    private fun end(p:Pending){
        if(current!==p)return
        current=null;serial++;stopRecognizer();runCatching{engine?.stop()}
    }
    fun stopFor(dialog:AlertDialog?){val p=current;if(p!=null&&p.dialog===dialog)end(p)}
    fun stopAll(){current?.let{end(it)};stopRecognizer();runCatching{engine?.stop()}}
    fun destroy(){stopAll();destroyed=true;ui.removeCallbacksAndMessages(null);engine?.shutdown();engine=null;ttsReady=false}
    private fun stopRecognizer(){
        val old=recognizer;recognizer=null
        old?.let{runCatching{it.cancel()};runCatching{it.destroy()}}
    }
    private fun fail(p:Pending,message:String){if(current===p){reveal(p);end(p);report(message+" Use the visible buttons.")}}
    private fun prompt(p:Pending){
        if(!active(p)){end(p);return}
        stopRecognizer();stopOtherAudio();runCatching{engine?.stop()}
        val ticket=++serial
        fun beginListening(){
            if(current===p&&ticket==serial)ui.postDelayed({
                if(active(p)&&ticket==serial)listen(p)
            },650)
        }
        fun speak(){
            if(!active(p)||ticket!=serial)return
            val t=engine ?: run{beginListening();return}
            val local=runCatching{t.voices?.firstOrNull{!it.isNetworkConnectionRequired&&it.locale.language==Locale.getDefault().language}
                ?:t.voices?.firstOrNull{!it.isNetworkConnectionRequired&&it.locale.language=="en"}}.getOrNull()
            if(local==null){
                report("No offline speech voice. Listening for your decision on the visible approval.")
                beginListening();return
            }
            t.setVoice(local)
            val id="approval-"+ticket
            t.setOnUtteranceProgressListener(object:UtteranceProgressListener(){
                override fun onStart(utteranceId:String?){}
                override fun onDone(utteranceId:String?){if(utteranceId==id)ui.post{beginListening()}}
                @Deprecated("Legacy callback")
                override fun onError(utteranceId:String?){if(utteranceId==id)ui.post{if(current===p&&ticket==serial)fail(p,"Spoken approval prompt failed.")}}
            })
            if(t.speak("Action requested. "+p.prompt+" Please state your decision after I finish speaking.",TextToSpeech.QUEUE_FLUSH,null,id)!=TextToSpeech.SUCCESS){
                fail(p,"Spoken approval prompt failed.")
            }
        }
        if(ttsReady){speak();return}
        engine?.shutdown()
        engine=TextToSpeech(activity){code->ui.post{
            if(destroyed||ticket!=serial||current!==p)return@post
            ttsReady=code==TextToSpeech.SUCCESS
            if(ttsReady)speak() else{
                report("Speech playback unavailable. Listening for your decision on the visible approval.")
                beginListening()
            }
        }}
        // If initialization or utterance completion hangs, the total timeout stops
        // the attempt; never start listening while playback might still be active.
    }
    private fun listen(p:Pending){
        if(!active(p)){end(p);return}
        if(p.attempts>=3){fail(p,"No unambiguous voice decision was received.");return}
        val offline=runCatching{SpeechRecognizer.isOnDeviceRecognitionAvailable(activity)}.getOrDefault(false)
        if(!offline&&(!systemFallback()||!SpeechRecognizer.isRecognitionAvailable(activity))){
            fail(p,"No usable on-device recognizer is available on this headset.");return
        }
        stopRecognizer();p.attempts++;p.ready=false
        val listening=++p.listenGeneration
        try{
            val sr=if(offline)SpeechRecognizer.createOnDeviceSpeechRecognizer(activity) else SpeechRecognizer.createSpeechRecognizer(activity)
            recognizer=sr
            fun valid()=active(p)&&recognizer===sr&&p.listenGeneration==listening
            fun retry(){
                stopRecognizer()
                if(active(p)&&p.attempts<3){
                    report("Voice decision unclear. Say approve, deny, cancel, stop or repeat.")
                    ui.postDelayed({if(active(p)&&recognizer==null)listen(p)},600)
                }else fail(p,"No unambiguous voice decision was received.")
            }
            sr.setRecognitionListener(object:RecognitionListener{
                override fun onReadyForSpeech(params:Bundle?){if(valid()){p.ready=true;reveal(p);report("Listening for approval: say Approve, Deny, Cancel, Stop or Repeat.")}}
                override fun onBeginningOfSpeech(){}
                override fun onRmsChanged(rmsdB:Float){}
                override fun onBufferReceived(buffer:ByteArray?){}
                override fun onEndOfSpeech(){}
                override fun onPartialResults(partialResults:Bundle?){}
                override fun onEvent(eventType:Int,params:Bundle?){}
                override fun onError(error:Int){
                    if(!valid())return
                    if(error==SpeechRecognizer.ERROR_NO_MATCH||error==SpeechRecognizer.ERROR_SPEECH_TIMEOUT)retry()
                    else fail(p,"Speech recognition unavailable (code "+error+").")
                }
                override fun onResults(results:Bundle?){
                    if(!valid())return
                    if(!p.ready||!p.shown){retry();return}
                    val hypotheses=results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?:arrayListOf()
                    val decision=ApprovalWords.parse(hypotheses,results?.getFloatArray(SpeechRecognizer.CONFIDENCE_SCORES))
                    if(decision==null){retry();return}
                    stopRecognizer()
                    if(!active(p)){end(p);return}
                    when(decision){
                        VoiceDecision.REPEAT->{p.attempts=0;prompt(p)}
                        VoiceDecision.APPROVE->{end(p);p.dialog.getButton(AlertDialog.BUTTON_POSITIVE)?.performClick()}
                        VoiceDecision.DENY,VoiceDecision.CANCEL->{end(p);p.dialog.getButton(AlertDialog.BUTTON_NEGATIVE)?.performClick()}
                        VoiceDecision.STOP->{end(p);p.stop()}
                    }
                }
            })
            sr.startListening(Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply{
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL,RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE,"en-GB")
                putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE,offline)
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS,false)
                putExtra(RecognizerIntent.EXTRA_MAX_RESULTS,3)
            })
            ui.postDelayed({if(valid())retry()},12_000L)
        }catch(_:Exception){fail(p,"Could not start headset speech recognition.")}
    }
}
