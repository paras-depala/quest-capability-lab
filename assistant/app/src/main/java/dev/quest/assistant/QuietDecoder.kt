package dev.quest.assistant

import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.atomic.AtomicBoolean

/** Single bounded speculative job. Only the microphone owner can publish a result. */
internal object QuietDecoder {
    private val occupied=AtomicBoolean()
    private val worker=Executors.newSingleThreadExecutor { r -> Thread(r,"quest-quiet-preview") }

    // The encoder runs at 50 Hz. Allow another two seconds of padding and
    // round up to whole blocks. Long dictation uses the original full model.
    fun context(samples:Int):Int {
        if(samples !in 32000..160000)return 0
        val frames=(samples+319)/320
        return maxOf(320,((frames+100+63)/64)*64)
    }

    fun decode(clip:ShortArray,short:Boolean,decision:Boolean,fast:Boolean,
               cancelled:()->Boolean,accept:((QuietTranscript?,Int)->Boolean)?=null,measureFallback:()->Unit={}):QuietTranscript? {
        fun pass(window:Int):QuietTranscript? {
            if(cancelled())return null
            val metrics=FloatArray(2)
            val text=if(window==0)QuietNative.decode(clip,metrics,short,decision)
                else QuietNative.decodeFast(clip,metrics,window)
            if(text.isNullOrBlank()||text.length>4000||metrics.any{!it.isFinite()})return null
            return QuietTranscript(text.trim(),metrics[0],metrics[1])
        }
        val window=if(fast&&!short&&!decision)context(clip.size) else 0
        if(window!=0){
            val first=pass(window)
            if(first?.usableForControl()==true||accept?.invoke(first,clip.size)==true)return first
            if(cancelled())return null
            measureFallback()
        }
        return pass(0)
    }

    // Unlike repeating a full greedy pass, use beam search with a second
    // encoder window. Nothing is cropped or prompted. Only typed agreement
    // can release a result. Recheck cancellation after native inference.
    fun retry(clip:ShortArray,pass:ContinuousVoice.Retry,first:QuietTranscript?,
              cancelled:()->Boolean):QuietTranscript? {
        if(cancelled())return null
        val second=if(ContinuousVoice.trackCheck(pass)){
            if(clip.size !in 32_000..64_000)return null
            val metrics=FloatArray(2)
            val text=QuietNative.decodeTrack(clip,metrics,512)
            if(text.isNullOrBlank()||text.length>4000||metrics.any{!it.isFinite()})null
                else QuietTranscript(text.trim(),metrics[0],metrics[1])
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
            {v,n->ContinuousVoice.retainPreview(v,false,true,n)}){fallback=true}
        val age=android.os.SystemClock.elapsedRealtime()-start
        val pass=ContinuousVoice.retryMode(first,true,clip.size,false,false,
            !fallback&&clip.size<=40_000&&age<=4000L)?:return first
        if(!ContinuousVoice.recoveryBudget(age,false,fallback,pass))
            return if(ContinuousVoice.trackCheck(pass))null else first
        return retry(clip,pass,first){android.os.SystemClock.elapsedRealtime()-start>15_000L}
    }

    class Preview {
        @Volatile var retried=false
            private set
        private var ticket:AtomicBoolean?=null
        private var pending:Future<QuietTranscript?>?=null
        fun invalidate(){
            ticket?.set(true)
            pending=null
            ticket=null
        }
        fun start(samples:ShortArray,count:Int,stopped:AtomicBoolean,accept:((QuietTranscript?,Int)->Boolean)?=null){
            if(stopped.get()||pending!=null||!occupied.compareAndSet(false,true))return
            val stale=AtomicBoolean()
            retried=false
            ticket=stale
            val copy=ShortArray(maxOf(32000,count))
            samples.copyInto(copy,0,0,count)
            pending=worker.submit<QuietTranscript?> {
                try { decode(copy,false,false,true,{stale.get()||stopped.get()},accept){retried=true} }
                finally { copy.fill(0);occupied.set(false) }
            }
        }
        fun pending()=pending!=null
        fun await()=pending?.get()
    }
}
