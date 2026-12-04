package dev.quest.assistant

/**
 * Accumulate only final recognition segments, never partial hypotheses.
 * A terminal callback can consume a prompt at most once.
 */
internal class SpokenPrompt {
    companion object {const val SILENCE_MS=2000L;const val MAX_LENGTH=24_000}
    private val segments=mutableListOf<String>()
    private var length=0
    private var ended=false
    private var overflow=false

    fun segment(text:String?) {
        if(ended||overflow)return
        val value=text?.trim().orEmpty()
        if(value.isEmpty())return
        val added=value.length+(if(segments.isEmpty())0 else 1)
        if(added>MAX_LENGTH-length){overflow=true;return}
        segments.add(value);length+=added
    }
    fun draft():String=segments.joinToString(" ")
    fun finish(whole:String?=null):String?{
        if(ended)return null
        ended=true
        if(overflow)return null
        // onResults is the entire utterance when normal recognition is used;
        // onEndOfSegmentedSession instead assembles the completed segments.
        val value=whole?.trim()?.takeIf{it.isNotEmpty()} ?: draft()
        return value.takeIf{it.isNotBlank()&&it.length<=MAX_LENGTH}
    }
    fun cancel(){ended=true}
}
