package dev.quest.assistant

/** One unanswered playback question. Never reconstruct authority from saved chat history. */
internal class PlaybackClarification private constructor(
    val original:String,private val question:String,private val expires:Long,
    private val operation:Long,private val epoch:Long,private val thread:String,
    private val account:String?,private val persona:String
) {
    companion object {
        private val intent=Regex("""^(?:(?:hey|assistant|quest|rosie|ah|okay|ok|please|yes|yeah|i mean|can you|would you|could you|will you|would you mind|could we|can we|let s|i want to|i wanna|i would like to|i d like to|i feel like|i want you to|go ahead and|just|now) )*(?:play|put on|watch|start playing|stream|show me|playing|watching|putting on)\b""")
        private val block=Regex("""\b(?:no|nope|not|don t|dont|didn t|wouldn t|never|cancel|abort|stop|instead|forget|ignore|later|tomorrow|yesterday|if|unless|then|also|before|after|buy|pay|rent|download|install|delete|remove|settings|subscribe|sign in|send|share|cast to|how|why|where|when|tell me|explain|what is|what s|can i|could i|should i|who|whether|wonder|remember|example|quote|available|availability|rather than|browser|netflix|hulu|prime video|disney plus|spotify)\b""")
        private val multiple=Regex("""\b(?:and|or) (?:play|watch|start|open|launch|close|stream|put on|show)\b""")
        private val clarification=Regex("""\b(?:which|what|who|did you mean|do you mean|can you clarify|could you clarify|title|channel|episode|season|video)\b""")
        private val proposed=Regex("""^(?:did|do) you mean (?:an? |the )?([\p{L}\p{N} .'-]{2,55}?) (?:youtube )?video\?""",RegexOption.IGNORE_CASE)
        private val yes=Regex("""^(?:yes|yeah|yep|correct|that s right)\b""")
        fun safe(text:String):Boolean {
            val p=MediaRules.normalized(text)
            return text.length in 1..350&&p.isNotBlank()&&!MediaRules.unsafe(text)&&
                text.none{it.isISOControl()||it in "@;/=<>"}&&!text.contains("://")&&
                !block.containsMatchIn(p)&&!multiple.containsMatchIn(p)
        }
        fun playback(text:String)=safe(text)&&intent.containsMatchIn(MediaRules.normalized(text))
        fun ask(original:String,question:String,now:Long,operation:Long,epoch:Long,thread:String,
                account:String?,persona:String):PlaybackClarification? {
            if(!playback(original)||question.length !in 3..500||'?' !in question||"https:" in question||
                !clarification.containsMatchIn(MediaRules.normalized(question)))return null
            return PlaybackClarification(original,question,now+120_000,operation,epoch,thread,account,persona)
        }
    }

    fun current(text:String,now:Long,op:Long,permission:Long,conversation:String,owner:String?,mode:String):Boolean {
        if(now>=expires||operation!=op||epoch!=permission||thread!=conversation||account!=owner||persona!=mode)return false
        val words=MediaRules.normalized(text)
        return safe(text)&&!playback(text)&&!text.trim().endsWith("?")&&
            !Regex("""^(?:open|launch|close|find|search|what|who|is|can|could|please open|write|give me|new chat|help|status)\b""").containsMatchIn(words)
    }

    fun confirmedCreator(text:String):String? {
        if(!yes.containsMatchIn(MediaRules.normalized(text)))return null
        return proposed.find(question.trim())?.groupValues?.get(1)?.takeIf{safe(it)&&!playback(it)}
    }

    fun combined(text:String):String {
        val detail=MediaRules.normalized(text).replace(yes,"").trim().removePrefix("i mean ")
        return original.trimEnd(' ','.','?',',')+" "+detail
    }
}
