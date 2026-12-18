package dev.quest.assistant

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.os.Handler
import android.os.Looper
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.sqrt

/** Only our own CPU-only JNI library. No system speech recognition service. */
internal object QuietNative {
    init{System.loadLibrary("questquiet")}
    external fun prepare(path:String):Boolean
    external fun lastWorkers():Int
    external fun cancelPreview(ticket:Long)
    external fun decodePreview(pcm:ShortArray,metrics:FloatArray,context:Int,ticket:Long):String?
    external fun decodeTrack(pcm:ShortArray,metrics:FloatArray,context:Int):String?
    external fun decodeSearch(pcm:ShortArray,metrics:FloatArray,context:Int):String?
    external fun decodeFast(pcm:ShortArray,metrics:FloatArray,context:Int):String?
    external fun decode(pcm:ShortArray,metrics:FloatArray,shortCommand:Boolean,decision:Boolean):String?
}

/**
 * An idle capture holds an AudioRecord input stream, not a repeatedly restarted
 * Android SpeechRecognizer session. PCM is memory-only, bounded, and cleared
 * on completion/cancellation. The worker never opens the microphone after stop.
 * The single worker serializes native model access across room/panel instances.
 */
internal class QuietSpeechCapture(private val context:Context,
    private val ready:()->Unit,private val result:(QuietTranscript?)->Unit,
    private val failure:(String)->Unit,
    private val approval:Boolean=false,private val armed:AtomicBoolean=AtomicBoolean(true),
    private val stage:(String)->Unit={},private val level:(Int,Int)->Unit={_,_->},
    private val interruptOnly:Boolean=false,private val playback:Boolean=false,
    private val backgroundCommands:Boolean=false,
    private val mediaNearby:Boolean=false,private val continuous:Boolean=false,private val pausedPlayer:Boolean=false,
    private val stremioPicker:Boolean=false,private val youtubePicker:Boolean=false,
    private val onUtterance:(()->Unit)?=null,
    private val queuedTurn:((Long)->Unit)?=null,
    private val onTurn:((Long,Long)->Unit)?=null,private val onDecode:((Boolean)->Unit)?=null,private val onSpeech:((Boolean)->Unit)?=null,
    private val practiceInput:Boolean?=null,
    private val levelTest:((AudioRecord,Boolean,Boolean)->Unit)?=null,
    private val onHold:((Boolean)->Unit)?=null){
    companion object {
        fun useAlternate(context:Context)=context.getSharedPreferences("local_voice_fit",Context.MODE_PRIVATE)
            .getBoolean("alternate_input",false)
        fun saveAlternate(context:Context,enabled:Boolean){
            context.getSharedPreferences("local_voice_fit",Context.MODE_PRIVATE).edit()
                .putBoolean("alternate_input",enabled).apply()
        }
        private const val MODEL_SHA256="4baf70dd0d7c4247ba2b81fafd9c01005ac77c2f9ef064e00dcf195d0e2fdd2f"
        private const val MODEL_SIZE=59721011L
        private val worker=Executors.newSingleThreadExecutor{r->Thread(r,"quest-quiet-speech")}
        private val decoder=Executors.newSingleThreadExecutor{r->Thread(r,"quest-live-decoder")}
        private val turns=java.util.concurrent.atomic.AtomicLong()
        private val stopSlots=java.util.concurrent.Semaphore(2)
        private val interruptWorker=Executors.newSingleThreadExecutor{r->Thread(r,"quest-stop-decoder")}
        private val slots=java.util.concurrent.Semaphore(2)
        private var modelReady=false // accessed only by worker
        internal fun modelPath(context:Context):String{
            val dir=File(context.noBackupFilesDir,"quiet-speech").apply{mkdirs()}
            val file=File(dir,"base-en-q5-1.bin")
            fun verified(f:File):Boolean{
                if(!f.isFile||f.length()!=MODEL_SIZE)return false
                val hash=MessageDigest.getInstance("SHA-256")
                f.inputStream().use{stream->
                    val b=ByteArray(64*1024)
                    while(true){val n=stream.read(b);if(n<0)break;hash.update(b,0,n)}
                }
                return hash.digest().joinToString(""){"%02x".format(it.toInt() and 255)}==MODEL_SHA256
            }
            if(!verified(file)){
                val temp=File(dir,"model.tmp")
                try{
                    context.assets.open("quiet-speech/model.bin").use{input->temp.outputStream().use{out->input.copyTo(out)}}
                    check(verified(temp)){"Model integrity check failed"}
                    if(file.exists())check(file.delete())
                    check(temp.renameTo(file))
                }finally{temp.delete()}
            }
            return file.absolutePath
        }
    }
    private val ui=Handler(Looper.getMainLooper())
    private val guard=MicrophoneGuard(::currentIssue,::notifyFailure)
    private val cancelled=guard.cancelled
    private val audio by lazy { requireNotNull(context.getSystemService(android.media.AudioManager::class.java)) }
    private val audioLock=Any()
    private var record:AudioRecord?=null
    fun start(){worker.execute{run()}}
    fun stop(){
        guard.stop()
        synchronized(audioLock){record?.let{runCatching{if(it.recordingState==AudioRecord.RECORDSTATE_RECORDING)it.stop()}}}
    }
    // Horizon mute and Android's concurrent capture policy are independent.
    // A one-shot recorder is closed during inference, but its permission and
    // system mute must still be checked when the result reaches the UI.
    private fun currentIssue():MicrophoneIssue? = try {
        val granted=context.checkSelfPermission(Manifest.permission.RECORD_AUDIO)==PackageManager.PERMISSION_GRANTED
        val silenced=synchronized(audioLock){record?.activeRecordingConfiguration?.isClientSilenced==true}
        MicrophoneIssue.detect(granted,audio.isMicrophoneMute,silenced)
    }catch(_:SecurityException){MicrophoneIssue.PERMISSION}
    catch(_:RuntimeException){MicrophoneIssue.UNAVAILABLE}
    private fun postReady(){ui.post{if(guard.available())ready()}}
    private fun postStage(text:String){ui.post{if(!cancelled.get())stage(text)}}
    private fun postLevel(rms:Int,threshold:Int){ui.post{if(!cancelled.get())level(rms,threshold)}}
    private fun fresh(lastVoice:Long)=guard.fresh(lastVoice,android.os.SystemClock.elapsedRealtime())
    private fun postResult(value:QuietTranscript?,lastVoice:Long){
        // Even an expired one-shot needs to let its owner reopen the microphone.
        ui.post{if(guard.available())result(value?.takeIf{fresh(lastVoice)})}
    }
    private fun notifyFailure(message:String){
        MicrophoneIssue.entries.firstOrNull{it.message==message}?.let{
            android.util.Log.i("QuestContinuous","mic_blocked reason="+it.name)
        }
        ui.post{if(guard.mayReportFailure())failure(message)}
    }
    private fun clearRecord(r:AudioRecord){
        synchronized(audioLock){
            if(record===r)record=null
            runCatching{if(r.recordingState==AudioRecord.RECORDSTATE_RECORDING)r.stop()}
            runCatching{r.release()}
        }
    }
    /** Capture stays live while the current clip is decoded. Only two pending clips may
     * exist and a change of owner or operation invalidates the whole capture. */
    private val shortPreview=stremioPicker&&(continuous||onHold!=null)
    private val ordinary=!interruptOnly&&!approval&&!backgroundCommands&&practiceInput==null&&levelTest==null
    private val acceptEarly:((QuietTranscript?,Int)->Boolean)?=when{
        !ordinary->null
        continuous||shortPreview->({v,n->QuietDecoder.retain(v,n,pausedPlayer,stremioPicker,!continuous,mediaNearby,youtubePicker)})
        // Panel and other barge-in captures do not inherit continuous media
        // recovery. A scoped settings question must still meet the prompt threshold.
        else->({v,_->youtubePicker&&v!=null&&RoutineControls.clear(v,true)&&YouTubeBrowse.parse(v.text,focused=true)!=null||
            RoutineControls.retain(v,mediaNearby||onHold!=null)||
            QuestControl.spoken(v,mediaNearby||onHold!=null)!=null||
            QuestControl.settingsPrompt(v,mediaNearby||onHold!=null)})
    }

    private fun firstPass(clip:ShortArray,early:QuietDecoder.Preview,stale:()->Boolean,
                          fallback:()->Unit):QuietTranscript? {
        if(!early.pending())return QuietDecoder.decode(clip,false,false,true,stale,acceptEarly,fallback)
        val value=early.await()
        return if(shortPreview)QuietDecoder.finishPreview(clip,value,stale,acceptEarly,early.limited,fallback) else value
    }

    // Keep the recording worker free while a bounded Stop-only clip is decoded.
    // A completed media task invalidates this owner even during native inference.
    private fun interruptClip(clip:ShortArray,lastVoice:Long){
        if(!stopSlots.tryAcquire()){
            clip.fill(0)
            android.util.Log.i("QuestContinuous","stop_queue_full")
            postResult(null,lastVoice)
            return
        }
        interruptWorker.execute {
            try{
                postResult(QuietDecoder.interrupt(clip){!fresh(lastVoice)},lastVoice)
            }catch(_:Exception){postResult(null,lastVoice)}
            catch(_:LinkageError){guard.fail("Local speech unavailable.")}
            finally{clip.fill(0);stopSlots.release()}
        }
    }

    // Accessed on the single live decoder thread.
    private var nextStatusRetry=0L
    private fun enqueue(clip:ShortArray,early:QuietDecoder.Preview,lastVoice:Long,brief:Boolean){
        val id=turns.incrementAndGet()
        val queued=android.os.SystemClock.elapsedRealtime()
        if(!slots.tryAcquire()){
            early.invalidate()
            clip.fill(0)
            android.util.Log.i("QuestContinuous","queue_full id="+id)
            return
        }
        ui.post{if(!cancelled.get()){queuedTurn?.invoke(id);onDecode?.invoke(true)}}
        decoder.execute{
            val began=android.os.SystemClock.elapsedRealtime()
            try{
                val stale={!fresh(lastVoice)}
                if(!stale()){
                    var fallback=false
                    val value=firstPass(clip,early,stale){fallback=true}
                    val first=android.os.SystemClock.elapsedRealtime()
                    fallback=fallback||early.pending()&&early.retried
                    val focused=pausedPlayer&&clip.size<=40_000
                    val pass=if(youtubePicker&&value!=null&&YouTubeBrowse.parse(value.text,focused=true)!=null)null
                        else ContinuousVoice.retryMode(value,stremioPicker,clip.size,focused,brief,
                        mediaNearby&&!fallback&&clip.size<=40_000&&first>=nextStatusRetry&&
                        slots.availablePermits()>0&&first-lastVoice<=4000L)
                    val useful=pass!=null
                    val retry=useful&&!stale()&&ContinuousVoice.recoveryBudget(first-lastVoice,slots.availablePermits()==0,fallback,pass)
                    if(useful&&!retry)android.util.Log.i("QuestContinuous","recovery_budget id="+id)
                    val answer=if(retry&&pass!=null){
                        if(pass==ContinuousVoice.Retry.STATUS)nextStatusRetry=first+8000L
                        QuietDecoder.retry(clip,pass,value,stale)
                    }else if(ContinuousVoice.trackCheck(pass))null else value
                    if(!stale()){
                        val kind=ContinuousVoice.kind(answer)
                        android.util.Log.i("QuestContinuous","decoded="+kind+" retry="+retry+
                            " pass="+(pass?.name?:"NONE")+" initial="+ContinuousVoice.kind(value)+" id="+id+" endpoint_ms="+(queued-lastVoice)+" queue_ms="+(began-queued)+
                            " first_ms="+(first-began)+" fallback="+fallback+" retry_ms="+(android.os.SystemClock.elapsedRealtime()-first)+
                            " ready_ms="+(android.os.SystemClock.elapsedRealtime()-lastVoice))
                        val safe=if(!brief||ContinuousVoice.briefAllowed(answer,pausedPlayer,stremioPicker,youtubePicker))answer else null
                        if(brief&&safe==null)android.util.Log.i("QuestContinuous","ignored kind=brief id="+id)
                        ui.post{
                            if(guard.available()&&fresh(lastVoice)){
                                onTurn?.invoke(id,lastVoice)
                                result(safe)
                            }
                        }
                    }
                }
            }catch(_:Exception){
                if(!cancelled.get())android.util.Log.i("QuestContinuous","decode_failed")
            }finally{
                clip.fill(0)
                early.invalidate()
                if(!fresh(lastVoice))
                    android.util.Log.i("QuestContinuous","expired_or_cancelled id="+id)
                ui.post{if(!cancelled.get())onDecode?.invoke(false)}
                slots.release()
            }
        }
    }
    @SuppressLint("MissingPermission")
    private fun run(){
        if(!guard.available())return
        val app=context.applicationContext
        val speechGate=onSpeech?.let{SpeechMuteGate()}
        fun signal(value:Boolean?){
            if(value!=null&&onSpeech!=null)ui.post{if(!cancelled.get())onSpeech.invoke(value)}
        }
        var preview=QuietDecoder.Preview()
        var lastVoice=0L
        var decodeStart=0L
        var held=false
        fun hold(value:Boolean){
            if(onHold==null||value==held)return
            held=value
            ui.post{if(!cancelled.get())onHold.invoke(value)}
        }
        val endpoint=if(continuous&&(pausedPlayer||mediaNearby))QuietEndpoint(32,5,adaptive=true)
            else if(onHold!=null)QuietEndpoint(40,7,adaptive=true)
            else if(practiceInput!=null&&!approval)QuietEndpoint()
            else QuietEndpoint.forTurn(interruptOnly,approval,backgroundCommands)
        val frame=ShortArray(QuietEndpoint.FRAME_SAMPLES)
        val ring=Array(QuietEndpoint.PREROLL_FRAMES){ShortArray(frame.size)}
        val utterance=ShortArray((QuietEndpoint.MAX_FRAMES+QuietEndpoint.PREROLL_FRAMES+2)*frame.size)
        var index=0;var ringCount=0;var used=0;var noise=30.0;var ticks=0;var voicedFrames=0
        var phase="loading the English model"
        var capturing=false
        var pcm:ShortArray?=null
        try{
            if(!modelReady){
                postStage("Loading local English speech model…")
                if(!QuietNative.prepare(modelPath(app)))error("Could not initialize local model")
                modelReady=true
            }
            if(!guard.available())return
            capturing=true
            postStage("Opening microphone…")
            val rate=QuietEndpoint.SAMPLE_RATE
            val minimum=AudioRecord.getMinBufferSize(rate,AudioFormat.CHANNEL_IN_MONO,AudioFormat.ENCODING_PCM_16BIT)
            if(minimum<=0)error("Unsupported audio format")
            // Prefer Android's recognizer input profile; fall back to the standard
            // physical microphone if that profile is unavailable.
            fun open(source:Int):AudioRecord?{
                val candidate=runCatching{AudioRecord(source,rate,AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,maxOf(minimum,frame.size*2*16))}.getOrNull()?:return null
                if(candidate.state==AudioRecord.STATE_INITIALIZED)return candidate
                candidate.release();return null
            }
            val alternate=!interruptOnly&&(practiceInput?:useAlternate(app))
            val preferred=if(alternate)MediaRecorder.AudioSource.MIC else MediaRecorder.AudioSource.VOICE_RECOGNITION
            val other=if(alternate)MediaRecorder.AudioSource.VOICE_RECOGNITION else MediaRecorder.AudioSource.MIC
            val r=(if(playback||mediaNearby)open(MediaRecorder.AudioSource.VOICE_COMMUNICATION)else null)
                ?:open(preferred)?:if(practiceInput==null)open(other)?:error("Microphone input unavailable")
                    else error("Practice input unavailable")
            var echo:AcousticEchoCanceler?=null
            try{
                val isolate=playback||interruptOnly||backgroundCommands||mediaNearby
                fun requestEcho(){
                    if(!isolate)return
                    runCatching{
                        if(echo==null&&AcousticEchoCanceler.isAvailable())echo=AcousticEchoCanceler.create(r.audioSessionId)
                        echo?.let{if(it.hasControl()&&!it.enabled)it.setEnabled(true)}
                    }
                }
                requestEcho()
                if(r.state!=AudioRecord.STATE_INITIALIZED)error("Microphone could not initialize")
                synchronized(audioLock){
                    if(cancelled.get())return
                    if(!guard.available())return
                    record=r;r.startRecording()
                    if(r.recordingState!=AudioRecord.RECORDSTATE_RECORDING)error("Microphone not recording")
                }
                var echoActive=false
                var previousProfile=""
                fun updateEcho(){
                    if(!isolate)return
                    val input=r.activeRecordingConfiguration
                    // Re-check the routed stream after start and while listening. Android may
                    // supply its own preprocessing or revoke control when routes change.
                    val systemEcho=runCatching{input?.effects?.any{
                        it.type==android.media.audiofx.AudioEffect.EFFECT_TYPE_AEC}==true}.getOrDefault(false)
                    if(!systemEcho)requestEcho()
                    echoActive=systemEcho||runCatching{echo?.enabled==true}.getOrDefault(false)
                    if(mediaNearby){
                        val profile="mic_profile source="+(input?.audioSource?:r.audioSource)+
                            " route="+(r.routedDevice?.type?:-1)+" echo="+echoActive
                        if(profile!=previousProfile)android.util.Log.i("QuestContinuous",profile)
                        previousProfile=profile
                    }
                }
                if(!guard.available())return
                updateEcho()
                // The attended level test uses the actual playback recorder and echo profile.
                // Its fixed windows never enter live recognition, dispatch or conversation.
                levelTest?.let { test ->
                    test(r,alternate,echoActive)
                    return
                }
                while(!cancelled.get()){
                    var n=0
                    while(n<frame.size&&!cancelled.get()){
                        val count=r.read(frame,n,frame.size-n,AudioRecord.READ_BLOCKING)
                        if(count<=0){if(cancelled.get())return;error("Microphone read stopped")}
                        n+=count
                    }
                    if(cancelled.get())return
                    // Wait for a real frame before advertising readiness. Poll
                    // every 200 ms even in silence and recheck at each endpoint.
                    if(ticks%10==0&&!guard.available())return
                    if(ticks==0)postReady()
                    var squares=0.0
                    for(v in frame){val x=v.toDouble();squares+=x*x}
                    val rms=sqrt(squares/frame.size)
                    val threshold=(if(alternate)maxOf(35.0,noise*2.3) else maxOf(50.0,noise*2.7)).coerceAtMost(1800.0)
                    val gate=if(mediaNearby&&!interruptOnly)maxOf(125.0,threshold*1.25) else threshold
                    val voiced=rms>=gate
                    if(++ticks%50==0){
                        updateEcho()
                        postLevel(rms.toInt(),kotlin.math.ceil(gate).toInt())
                    }
                    // Never accumulate approval audio before the dialog is actually
                    // visible. Its UI owner releases the arm after showing it.
                    if(!armed.get()){
                        preview.invalidate();endpoint.reset();utterance.fill(0,0,used);used=0
                        ring.forEach{it.fill(0)};ringCount=0;index=0;continue
                    }
                    if(!endpoint.active&&!voiced)noise=(noise*.94+rms*.06).coerceIn(10.0,650.0)
                    if(!endpoint.active){
                        frame.copyInto(ring[index])
                        index=(index+1)%ring.size;ringCount=minOf(ringCount+1,ring.size)
                    }
                    if(voiced){
                        lastVoice=android.os.SystemClock.elapsedRealtime()
                        preview.invalidate()
                    }
                    signal(speechGate?.accept(voiced))
                    when(endpoint.accept(voiced)){
                        QuietEndpoint.Event.WAIT->Unit
                        QuietEndpoint.Event.START->{
                            onUtterance?.let{start->ui.post{if(!cancelled.get())start()}}
                            postStage(when{interruptOnly->"Hearing possible interruption…";approval->"Hearing your decision…";else->"Hearing speech…"})
                            used=0
                            voicedFrames=3
                            for(i in 0 until ringCount){
                                val b=ring[(index-ringCount+i+ring.size)%ring.size]
                                b.copyInto(utterance,used);used+=b.size
                            }
                        }
                        QuietEndpoint.Event.CONTINUE->{
                            if(voiced)voicedFrames++
                            if(endpoint.sustained)hold(true)
                            if(used+frame.size>utterance.size)error("Voice buffer exceeded")
                            frame.copyInto(utterance,used);used+=frame.size
                            if(ordinary&&endpoint.previewDue){
                                decodeStart=android.os.SystemClock.elapsedRealtime()
                                preview.start(utterance,used,cancelled,acceptEarly,shortPreview)
                            }
                        }
                        QuietEndpoint.Event.DROP->{
                            if(continuous)android.util.Log.i("QuestContinuous","endpoint_drop")
                            signal(speechGate?.clear())
                            hold(false)
                            preview.invalidate()
                            // Ambiguous/noisy/overlong recordings never become commands.
                            utterance.fill(0,0,used);used=0
                            ring.forEach{it.fill(0)};ringCount=0;index=0
                            postStage("Incomplete or overlong audio discarded. Listening…")
                        }
                        QuietEndpoint.Event.COMPLETE->{
                            if(!guard.available())return
                            if(!continuous&&!shortPreview&&preview.pending())break
                            // Preserve a little trailing silence; discard the rest.
                            val kept=if(interruptOnly||approval||backgroundCommands)used.coerceAtLeast(frame.size)
                                else (used-(endpoint.completedSilence-QuietEndpoint.PREVIEW_AT)*frame.size).coerceAtLeast(frame.size)
                            val clip=ShortArray(maxOf(kept,rate*2))
                            utterance.copyInto(clip,0,0,kept)
                            if(continuous){
                                val early=preview
                                preview=QuietDecoder.Preview()
                                signal(speechGate?.clear())
                                enqueue(clip,early,lastVoice,(pausedPlayer||mediaNearby)&&voicedFrames<12)
                                utterance.fill(0,0,used);used=0
                                ring.forEach{it.fill(0)};ringCount=0;index=0
                                lastVoice=0L;decodeStart=0L
                                continue
                            }
                            pcm=clip
                            break
                        }
                    }
                }
            }finally{runCatching{echo?.release()};clearRecord(r)}
            capturing=false
            val closed=android.os.SystemClock.elapsedRealtime()
            if(cancelled.get())return
            if(interruptOnly&&onDecode!=null){
                val clip=pcm?:return
                pcm=null
                interruptClip(clip,lastVoice)
                return
            }
            phase="decoding speech"
            postStage(if(interruptOnly)"Checking for Stop or Abort…" else "Transcribing locally…")
            var retry=false
            val value=if(ordinary&&shortPreview){
                if(!preview.pending())decodeStart=android.os.SystemClock.elapsedRealtime()
                firstPass(pcm?:return,preview,cancelled::get){retry=true}
            }else if(preview.pending())preview.await() else {
                decodeStart=android.os.SystemClock.elapsedRealtime()
                QuietDecoder.decode(pcm?:return,approval||interruptOnly||backgroundCommands,
                    approval&&!interruptOnly,ordinary,cancelled::get,acceptEarly){retry=true}
            }
            if(cancelled.get())return
            val end=android.os.SystemClock.elapsedRealtime()
            if(ordinary)android.util.Log.i("QuestVoiceTiming",
                "end_ms="+(closed-lastVoice)+" start_ms="+(decodeStart-lastVoice)+
                " ready_ms="+(end-lastVoice)+" overlap="+preview.pending()+" retry="+(retry||preview.retried)+" usable="+(value?.usableForPrompt()==true))
            postResult(value,lastVoice)
        }catch(ex:Exception){
            if(capturing){
                if(guard.available())guard.fail(MicrophoneIssue.UNAVAILABLE.message)
            }else guard.fail("Local speech failed while "+phase+". Restart Voice Mode or type.")
        }
        catch(_:LinkageError){guard.fail("The local speech engine could not load. Voice Mode stopped.")}
        finally{preview.invalidate();frame.fill(0);ring.forEach{it.fill(0)};utterance.fill(0);pcm?.fill(0)}
    }
}
