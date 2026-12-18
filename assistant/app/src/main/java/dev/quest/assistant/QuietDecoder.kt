package dev.quest.assistant

import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/** Single bounded speculative job. Only the microphone owner can publish a result. */
internal object QuietDecoder {
    private val occupied=AtomicBoolean()
    private val previews=AtomicLong()
    private val worker=Executors.newSingleThreadExecutor { r -> Thread(r,"quest-quiet-preview").apply{isDaemon=true} }
    // The native model is serial. Queue here so ownership can be rechecked
    // after waiting, before a superseded preview consumes another inference.
    private val inference=ReentrantLock(true)

    // The encoder runs at 50 Hz. Allow another two seconds of padding and
    // round up to whole blocks. Long dictation uses the original full model.
    fun context(samples:Int):Int {
        if(samples !in 32000..160000)return 0
        val frames=(samples+319)/320
        return maxOf(320,((frames+100+63)/64)*64)
    }

    private fun nativePass(clip:ShortArray,window:Int,short:Boolean,decision:Boolean,
                     cancelled:()->Boolean,preview:Long=0,onLimit:()->Unit={}):QuietTranscript? {
        val metrics=FloatArray(3)
        val waiting=System.nanoTime()
        val text=inference.withLock{
            if(cancelled())return null
            val wait=(System.nanoTime()-waiting)/1_000_000L
            if(wait>=100)android.util.Log.i("QuestContinuous","inference_wait_ms="+wait)
            when{
                preview>0->QuietNative.decodePreview(clip,metrics,window,preview)
                window==0->QuietNative.decode(clip,metrics,short,decision)
                decision->QuietNative.decodeTrack(clip,metrics,window)
                short->QuietNative.decodeSearch(clip,metrics,window)
                else->QuietNative.decodeFast(clip,metrics,window)
            }
        }
        if(cancelled())return null
        if(metrics[2]!=0f||clip.size<=64000&&text!=null&&text.length>500){
            onLimit()
            android.util.Log.i("QuestContinuous","decode_limit pass="+when{
                preview>0->"preview"
                decision->"beam"
                window!=0->"fast"
                else->"full"
            })
            return null
        }
        if(text.isNullOrBlank()||text.length>4000||metrics.any{!it.isFinite()})return null
        return QuietTranscript(text.trim(),metrics[0],metrics[1])
    }

    fun decode(clip:ShortArray,short:Boolean,decision:Boolean,fast:Boolean,
               cancelled:()->Boolean,accept:((QuietTranscript?,Int)->Boolean)?=null,measureFallback:()->Unit={}):QuietTranscript? {
        val window=if(fast&&!short&&!decision)context(clip.size) else 0
        if(window==0)return nativePass(clip,0,short,decision,cancelled)
        var limited=false
        val first=nativePass(clip,window,false,false,cancelled,onLimit={limited=true})
        return finishPreview(clip,first,cancelled,accept,limited,measureFallback)
    }

    /** One fixed-window measurement. No recovery, dispatch or action history. */
    fun levelSample(clip:ShortArray,cancelled:()->Boolean):QuietTranscript? {
        require(clip.size in 32_000..64_000)
        return nativePass(clip,context(clip.size),false,false,cancelled)
    }

    fun interrupt(clip:ShortArray,cancelled:()->Boolean):QuietTranscript? {
        val window=context(clip.size)
        val fast=if(window==0)null else nativePass(clip,window,false,false,cancelled)
        if(cancelled())return null
        if(AbortWords.recognized(fast)!=null)return fast
        // Keep the original short-command fallback even on a confident non-Stop.
        return nativePass(clip,0,true,false,cancelled)?.takeIf{!cancelled()&&AbortWords.recognized(it)!=null}
    }

    fun retain(value:QuietTranscript?,samples:Int,paused:Boolean,stremio:Boolean,barge:Boolean,
               media:Boolean=false,youtube:Boolean=false):Boolean {
        if(youtube&&value!=null&&RoutineControls.clear(value,true)&&YouTubeBrowse.parse(value.text,focused=true)!=null)return true
        if(RoutineControls.retain(value,media||barge))return true
        if(stremio&&AbortWords.recognized(value)!=null)return true
        if(QuestControl.spoken(value,media||barge)!=null||QuestControl.settingsPrompt(value,media||barge))return true
        if(barge)return stremio&&samples in 32_000..64_000&&ContinuousVoice.localPlayer(value)!=null
        return ContinuousVoice.retainPreview(value,paused,stremio,samples)
    }

    // Stremio previews do the short pass only. The endpoint owns the decision
    // to spend time on a full fallback once the user has really finished.
    fun finishPreview(clip:ShortArray,first:QuietTranscript?,cancelled:()->Boolean,
                      accept:((QuietTranscript?,Int)->Boolean)?,limited:Boolean=false,
                      measureFallback:()->Unit):QuietTranscript?{
        if(cancelled())return null
        // Never commit an unusable short preview, regardless of its score.
        // The fallback reads the complete original clip, never a text prefix.
        val overflow=limited||clip.size<=64000&&first!=null&&first.text.length>500
        if(!overflow&&(first?.usableForControl()==true||accept?.invoke(first,clip.size)==true))return first
        measureFallback()
        // Retry only an actual overflow with a wider window on the entire clip.
        // Silence, ordinary low confidence and long dictation retain their original path.
        if(overflow&&clip.size in 32_000..64_000){
            val wide=nativePass(clip,448,false,false,cancelled)
            if(cancelled())return null
            if(wide!=null&&(AbortWords.recognized(wide)!=null||
                wide.usableForControl()&&wide.noSpeech<=.35f&&MediaConversation.parse(wide.text)!=null||
                accept?.invoke(wide,clip.size)==true))return wide
        }
        return nativePass(clip,0,false,false,cancelled)
    }

    // Unlike repeating a full greedy pass, use beam search with a second
    // encoder window. Nothing is cropped or prompted. Only typed agreement
    // can release a result. Recheck cancellation after native inference.
    fun retry(clip:ShortArray,pass:ContinuousVoice.Retry,first:QuietTranscript?,
              cancelled:()->Boolean):QuietTranscript? {
        val second=if(ContinuousVoice.trackCheck(pass)){
            if(clip.size !in 32_000..64_000)return null
            nativePass(clip,512,true,true,cancelled)
        }else if(pass==ContinuousVoice.Retry.SEARCH&&clip.size in 32_000..64_000){
            // Only a deliberate search or Stop can be recovered here.
            nativePass(clip,512,true,false,cancelled)
        }else decode(clip,true,pass==ContinuousVoice.Retry.PAUSED,false,cancelled)
        if(cancelled())return null
        val result=ContinuousVoice.resolveRetry(pass,first,second)?:return null
        if(!ContinuousVoice.trackCheck(pass)||AbortWords.recognized(result)!=null)return result
        return result.copy(recoveredTrack=PlayerWords.parse(result.text)?:return null)
    }

    // Fixed synthetic benchmark entry point. No microphone, dispatch or stored speech.
    fun stremioProbe(clip:ShortArray):QuietTranscript?{
        val start=android.os.SystemClock.elapsedRealtime()
        var fallback=false
        val first=decode(clip,false,false,true,{false},
            {v,n->retain(v,n,false,true,false)}){fallback=true}
        val age=android.os.SystemClock.elapsedRealtime()-start
        val pass=ContinuousVoice.retryMode(first,true,clip.size,false,false,
            !fallback&&clip.size<=40_000&&age<=4000L)?:return first
        if(!ContinuousVoice.recoveryBudget(age,false,fallback,pass))
            return if(ContinuousVoice.trackCheck(pass))null else first
        return retry(clip,pass,first){android.os.SystemClock.elapsedRealtime()-start>15_000L}
    }

    class Preview {
        @Volatile var limited=false
            private set
        @Volatile var retried=false
            private set
        private var ticket:AtomicBoolean?=null
        private var job=0L
        private var pending:Future<QuietTranscript?>?=null
        fun invalidate(){
            ticket?.set(true)
            if(job>0&&pending?.isDone==false)QuietNative.cancelPreview(job)
            job=0L
            pending=null
            ticket=null
        }
        fun start(samples:ShortArray,count:Int,stopped:AtomicBoolean,accept:((QuietTranscript?,Int)->Boolean)?=null,
                  shortPreview:Boolean=false){
            val window=context(maxOf(32000,count))
            if(shortPreview&&window==0)return
            if(stopped.get()||pending!=null||!occupied.compareAndSet(false,true))return
            val stale=AtomicBoolean()
            retried=false
            limited=false
            ticket=stale
            val id=if(shortPreview)previews.incrementAndGet() else 0L
            job=id
            val copy=ShortArray(maxOf(32000,count))
            samples.copyInto(copy,0,0,count)
            pending=worker.submit<QuietTranscript?> {
                val cancelled={stale.get()||stopped.get()}
                try {
                    if(shortPreview)nativePass(copy,window,false,false,cancelled,id){limited=true}
                    else decode(copy,false,false,true,cancelled,accept){retried=true}
                }
                finally { copy.fill(0);occupied.set(false) }
            }
        }
        fun pending()=pending!=null
        fun await()=pending?.get()
    }
}
