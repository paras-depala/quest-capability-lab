package dev.quest.assistant

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Handler
import android.os.Looper
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.sqrt

internal data class QuietTranscript(val text:String,val confidence:Float)

/** Only our own CPU-only JNI library. No system speech recognition service. */
internal object QuietNative {
    init{System.loadLibrary("questquiet")}
    external fun prepare(path:String):Boolean
    external fun decode(pcm:ShortArray,metrics:FloatArray):String?
}

/**
 * An idle capture holds an AudioRecord input stream, not a repeatedly restarted
 * Android SpeechRecognizer session. PCM is memory-only, bounded, and cleared
 * on completion/cancellation. The worker never opens the microphone after stop.
 * The single worker serializes native model access across room/panel instances.
 */
internal class QuietSpeechCapture(private val context:Context,
    private val ready:()->Unit,private val result:(QuietTranscript?)->Unit,
    private val failure:(String)->Unit){
    companion object {
        private const val MODEL_SHA256="c77c5766f1cef09b6b7d47f21b546cbddd4157886b3b5d6d4f709e91e66c7c2b"
        private const val MODEL_SIZE=32166155L
        private val worker=Executors.newSingleThreadExecutor{r->Thread(r,"quest-quiet-speech")}
        private var modelReady=false // accessed only by worker
        private fun modelPath(context:Context):String{
            val dir=File(context.noBackupFilesDir,"quiet-speech").apply{mkdirs()}
            val file=File(dir,"tiny-en-q5-1.bin")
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
    private val cancelled=AtomicBoolean(false)
    private val audioLock=Any()
    private var record:AudioRecord?=null
    fun start(){worker.execute{run()}}
    fun stop(){
        cancelled.set(true)
        synchronized(audioLock){record?.let{runCatching{if(it.recordingState==AudioRecord.RECORDSTATE_RECORDING)it.stop()}}}
    }
    private fun postReady(){ui.post{if(!cancelled.get())ready()}}
    private fun postResult(value:QuietTranscript?){ui.post{if(!cancelled.get())result(value)}}
    private fun postFailure(message:String){ui.post{if(!cancelled.get())failure(message)}}
    private fun clearRecord(r:AudioRecord){
        synchronized(audioLock){
            if(record===r)record=null
            runCatching{if(r.recordingState==AudioRecord.RECORDSTATE_RECORDING)r.stop()}
            runCatching{r.release()}
        }
    }
    @SuppressLint("MissingPermission")
    private fun run(){
        if(cancelled.get())return
        val app=context.applicationContext
        if(app.checkSelfPermission(Manifest.permission.RECORD_AUDIO)!=PackageManager.PERMISSION_GRANTED){
            postFailure("Microphone permission has not been granted.");return
        }
        val endpoint=QuietEndpoint()
        val frame=ShortArray(QuietEndpoint.FRAME_SAMPLES)
        val ring=Array(QuietEndpoint.PREROLL_FRAMES){ShortArray(frame.size)}
        val utterance=ShortArray((QuietEndpoint.MAX_FRAMES+QuietEndpoint.PREROLL_FRAMES+2)*frame.size)
        var index=0;var ringCount=0;var used=0;var noise=70.0
        var pcm:ShortArray?=null
        try{
            if(!modelReady){
                if(!QuietNative.prepare(modelPath(app)))error("Could not initialize local model")
                modelReady=true
            }
            if(cancelled.get())return
            val rate=QuietEndpoint.SAMPLE_RATE
            val minimum=AudioRecord.getMinBufferSize(rate,AudioFormat.CHANNEL_IN_MONO,AudioFormat.ENCODING_PCM_16BIT)
            if(minimum<=0)error("Unsupported audio format")
            val r=AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION,rate,
                AudioFormat.CHANNEL_IN_MONO,AudioFormat.ENCODING_PCM_16BIT,maxOf(minimum,frame.size*2*16))
            try{
                if(r.state!=AudioRecord.STATE_INITIALIZED)error("Microphone could not initialize")
                synchronized(audioLock){
                    if(cancelled.get())return
                    if(app.checkSelfPermission(Manifest.permission.RECORD_AUDIO)!=PackageManager.PERMISSION_GRANTED)error("Permission withdrawn")
                    record=r;r.startRecording()
                    if(r.recordingState!=AudioRecord.RECORDSTATE_RECORDING)error("Microphone not recording")
                }
                postReady()
                while(!cancelled.get()){
                    var n=0
                    while(n<frame.size&&!cancelled.get()){
                        val count=r.read(frame,n,frame.size-n,AudioRecord.READ_BLOCKING)
                        if(count<=0){if(cancelled.get())return;error("Microphone read stopped")}
                        n+=count
                    }
                    if(cancelled.get())return
                    var squares=0.0
                    for(v in frame){val x=v.toDouble();squares+=x*x}
                    val rms=sqrt(squares/frame.size)
                    val threshold=maxOf(100.0,noise*3.0).coerceAtMost(2500.0)
                    val voiced=rms>=threshold
                    if(!endpoint.active&&!voiced)noise=(noise*.96+rms*.04).coerceIn(25.0,1000.0)
                    if(!endpoint.active){
                        frame.copyInto(ring[index])
                        index=(index+1)%ring.size;ringCount=minOf(ringCount+1,ring.size)
                    }
                    when(endpoint.accept(voiced)){
                        QuietEndpoint.Event.WAIT->Unit
                        QuietEndpoint.Event.START->{
                            used=0
                            for(i in 0 until ringCount){
                                val b=ring[(index-ringCount+i+ring.size)%ring.size]
                                b.copyInto(utterance,used);used+=b.size
                            }
                        }
                        QuietEndpoint.Event.CONTINUE->{
                            if(used+frame.size>utterance.size)error("Voice buffer exceeded")
                            frame.copyInto(utterance,used);used+=frame.size
                        }
                        QuietEndpoint.Event.DROP->{
                            // Ambiguous/noisy/overlong recordings never become commands.
                            utterance.fill(0,0,used);used=0
                            ring.forEach{it.fill(0)};ringCount=0;index=0
                        }
                        QuietEndpoint.Event.COMPLETE->{
                            // Preserve a little trailing silence; discard the rest.
                            val kept=(used-(QuietEndpoint.SILENT_FRAMES-15)*frame.size).coerceAtLeast(frame.size)
                            val clip=ShortArray(maxOf(kept,rate*2))
                            utterance.copyInto(clip,0,0,kept)
                            pcm=clip
                            break
                        }
                    }
                }
            }finally{clearRecord(r)}
            val clip=pcm?:return
            if(cancelled.get())return
            val metrics=FloatArray(2)
            val text=QuietNative.decode(clip,metrics)?.trim().orEmpty()
            if(cancelled.get())return
            val confidence=metrics[0];val noSpeech=metrics[1]
            postResult(if(text.isNotBlank()&&text.length<=4000&&confidence.isFinite()&&noSpeech.isFinite()&&confidence>=.80f&&noSpeech<=.45f)
                QuietTranscript(text,confidence)else null)
        }catch(_:Exception){postFailure("Local speech recognition is unavailable. Voice navigation stopped; use Speak or restart voice controls.")}
        catch(_:LinkageError){postFailure("The local speech engine could not load. Voice navigation stopped; use Speak.")}
        finally{frame.fill(0);ring.forEach{it.fill(0)};utterance.fill(0);pcm?.fill(0)}
    }
}
