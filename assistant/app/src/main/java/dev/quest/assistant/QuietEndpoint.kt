package dev.quest.assistant

/** 20 ms PCM frames. Ordinary turns allow more time after a mid-sentence pause. */
internal class QuietEndpoint(val silenceFrames:Int=SILENT_FRAMES,private val minVoicedFrames:Int=12,
    private val maxFrames:Int=MAX_FRAMES,private val allowBoundedStopWindow:Boolean=false,
    private val adaptive:Boolean=false) {
    init { require(silenceFrames in 25..SILENT_FRAMES); require(minVoicedFrames in 3..20);require(maxFrames in 80..MAX_FRAMES) }
    companion object {
        // A wake phrase or "Status" is shorter than a conversational turn.
        // Only interrupt detection may interpret a bounded continuous window.
        fun forTurn(interruptOnly:Boolean,approval:Boolean,backgroundCommands:Boolean)=when {
            interruptOnly -> QuietEndpoint(25,5,120,true)
            approval || backgroundCommands -> QuietEndpoint(45,5)
            else -> QuietEndpoint(40,adaptive=true)
        }
        const val PREVIEW_AT=15
        const val SAMPLE_RATE=16_000
        const val FRAME_SAMPLES=320
        const val PREROLL_FRAMES=15
        const val SILENT_FRAMES=100
        const val MAX_FRAMES=1380
    }
    enum class Event { WAIT, START, CONTINUE, COMPLETE, DROP }
    private var lead=0
    private var voicedCount=0
    private var quiet=0
    private var frames=0
    private var paused=false
    val sustained get()=active && voicedCount>=7
    var completedSilence=0
        private set
    val previewDue get()=adaptive && quiet==PREVIEW_AT && voicedCount>=minVoicedFrames && frames<=500
    private fun requiredSilence()=when {
        !adaptive -> silenceFrames
        frames-quiet>=500 -> SILENT_FRAMES
        paused || frames-quiet>=300 -> 70
        else -> silenceFrames
    }
    var active=false
        private set
    fun accept(voiced:Boolean):Event {
        if(!active){
            lead=if(voiced)lead+1 else 0
            if(lead<3)return Event.WAIT
            active=true;frames=lead;voicedCount=lead;quiet=0
            return Event.START
        }
        frames++
        if(voiced){if(quiet>=PREVIEW_AT)paused=true;voicedCount++;quiet=0}else quiet++
        if(quiet>=requiredSilence()){
            completedSilence=quiet
            val complete=voicedCount>=minVoicedFrames
            reset()
            return if(complete)Event.COMPLETE else Event.DROP
        }
        // Never execute a command cut off in the middle of an utterance.
        if(frames>=maxFrames){
            val complete=allowBoundedStopWindow&&voicedCount>=minVoicedFrames
            reset()
            return if(complete)Event.COMPLETE else Event.DROP
        }
        return Event.CONTINUE
    }
    fun reset(){lead=0;voicedCount=0;quiet=0;frames=0;paused=false;active=false}
}
