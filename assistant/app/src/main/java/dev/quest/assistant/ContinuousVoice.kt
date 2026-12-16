package dev.quest.assistant

/** Local gate before conversation, tools, history or network. Never use recognition
 * confidence as proof of speaker identity. Media speech is treated as untrusted. */
internal object ContinuousVoice {
    private val request = Regex("""^(?:(?:hey |okay )?rosie |please |can you |could you |would you |i want to |i d like to |i wanna |let s |just |now )*(?:play|watch|put on|start playing|search|find|select|choose|go back|rewind|skip|jump|show me|pause|resume|next episode|switch to|try|open|close stremio|it s buffering|its buffering|it is buffering|it s still buffering|still buffering|the video is buffering|this is buffering|drop to|lower the quality)\b""")
    private val incidental = Regex("""^(?:thank you(?: for watching)?|thanks(?: for watching)?|subscribe|like and subscribe|you|music|applause|silence|subtitles|bye|goodbye)$""")
    private val addressed = Regex("""^(?:hey )?rosie\b""")
    fun playing(context:android.content.Context):Boolean {
        val audio=context.getSystemService(android.media.AudioManager::class.java)
        if(!audio.isMusicActive)return false
        // On Quest the idle system mixer can keep the game channel active even on a silent search page.
        val configs=runCatching{audio.activePlaybackConfigurations}.getOrNull()?:return true
        return configs.isEmpty()||configs.any{c->
            c.audioAttributes.usage!=android.media.AudioAttributes.USAGE_GAME||
                c.audioAttributes.contentType!=android.media.AudioAttributes.CONTENT_TYPE_UNKNOWN
        }
    }
    fun accept(value: QuietTranscript?, media: Boolean, followUp: Boolean, previous: String): Boolean {
        if (value == null || !value.usableForPrompt() || value.confidence !in 0f..1f || value.noSpeech !in 0f..1f) return false
        val words = MediaRules.normalized(value.text)
        if (words.isEmpty() || words.length > 500 || incidental.matches(words) ||
            ApprovalWords.decisionPhrase(value.text) || AbortWords.command(value.text) != null ||
            previous.isNotEmpty() && VoiceTurnRouter.echo(value.text,previous)) return false
        if (MediaConversation.searchOnly(value.text))return true
        if (media) {
            if (!value.usableForControl() || value.noSpeech > .35f) return false
            if (!request.containsMatchIn(words) && !addressed.containsMatchIn(words) && !followUp && MediaConversation.parse(value.text)==null) return false
        }
        return value.usableForControl() || (!media && value.confidence >= .65f && !request.containsMatchIn(words))
    }
    fun kind(v:QuietTranscript?):String=when{
        v==null->"empty"
        AbortWords.recognized(v)!=null->"stop"
        !v.usableForPrompt()->"unclear"
        incidental.matches(MediaRules.normalized(v.text))->"incidental"
        MediaConversation.searchOnly(v.text)->"search"
        v.usableForControl()->"control_score"
        else->"conversation_score"
    }
    fun needsSearchRetry(value:QuietTranscript?)=kind(value) in setOf("empty","unclear","incidental")
    fun recover(first:QuietTranscript?,second:QuietTranscript?):QuietTranscript?{
        if(!needsSearchRetry(first)||second==null)return first
        if(AbortWords.recognized(second)!=null)return second
        return if(second.usableForPrompt()&&MediaConversation.searchOnly(second.text))second else first
    }
    fun clean(text:String) = text.trim().replace(Regex("""^(?:hey\s+)?rosie[,\s:]+""",RegexOption.IGNORE_CASE),"").trim()
}
