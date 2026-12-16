package dev.quest.assistant

/** One automatic reader across panel and background. Explicit Read stays available. */
internal class ReplySpeech {
    var serial=0L
        private set
    private var eligible=false
    private var claimed=false

    fun publish(episodePlaying:Boolean=false,cancelled:Boolean=false){
        serial++
        eligible=!episodePlaying&&!cancelled
        claimed=false
    }

    fun claim(id:Long):Boolean {
        if(id!=serial||!eligible||claimed)return false
        claimed=true
        return true
    }

    fun release(id:Long){
        if(id==serial)claimed=false
    }
}
