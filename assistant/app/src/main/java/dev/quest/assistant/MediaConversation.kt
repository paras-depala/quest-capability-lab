package dev.quest.assistant

/** Explicit follow-ups for the active media session. No result text is sent to a model. */
internal object MediaConversation {
    sealed interface Step
    data class Search(val query:String,val closeStremio:Boolean=false,val contextual:Boolean=false):Step
    data class Pick(val index:Int?=null,val title:String?=null):Step
    data class Faster(val ceiling:Int?=null):Step
    data class Seek(val seconds:Int):Step
    private val prefix=Regex("""^(?:(?:please|can you|could you|would you|now|no|actually|just) )+""")
    private val split=Regex("""\b(?:and then|then|and|or) (?:search|play|open|install|launch|close|select|go|buy|send|delete|stop|find|watch)\b""")
    private val search=Regex("""^(close (?:stremio|streamio|stromio)(?: (?:2|two) ?d)? (?:and then |then |and ))?(go back (?:and |then )?)?(?:search|look)(?: (?:on )?(you ?tube))? for (.+?)(?: instead)?$""")
    private val order=listOf("first","second","third","fourth","fifth","sixth","seventh","eighth","ninth","tenth")
    private val pick=Regex("""^(?:play|select|choose|open) (?:the )?(?:(?:video|result) (?:number )?)?(\w+)(?: one| video| result)?$""")
    private val named=Regex("""^(?:(?:play|select|choose|open) )?(?:the )?(?:one|video|result) (?:with (?:the )?(?:title )?|called |titled )(.+?)(?: in (?:the |its )?title)?$""")
    private val buffering=Regex("""^(?:(?:it s|it is|its|that s|the video is|this is) )?(?:still |keeps )?buffering(?: (?:can you |please )?(?:find|try|switch to|use|play|pick|give me) (?:a |an )?(?:higher speed|faster|better|different|another|lower quality|quicker)(?: (?:link|stream|source|one|video))?(?: (?:which|that) (?:works|loads|plays|runs) faster)?)?$""")
    private val change=Regex("""^(?:(?:find|try|switch to|use|play|pick|give me) (?:something faster|(?:a |an )?(?:faster|different|another|lower quality|higher speed|better) (?:link|stream|source|one))|lower the quality|drop the quality)$""")
    private val quality=Regex("""^(?:drop (?:it )?to|try|switch to|use|lower (?:the quality )?to) (1080|720|480|360) ?p?(?: instead)?$""")
    private val seek=Regex("""^(rewind|go back|skip back|go forward|skip forward|fast forward)(?: by)? (\d+|ten|twenty|thirty|sixty|one|two) (seconds?|minutes?)$""")
    private fun valid(s:String)=s.length in 2..150 && !MediaRules.unsafe(s) && !split.containsMatchIn(s)
    private fun singleRequest(words:String):String {
        val parts=words.split(" ")
        if(parts.size<6||parts.size%2!=0)return words
        val half=parts.size/2
        if(parts.take(half)!=parts.drop(half))return words
        val once=parts.take(half).joinToString(" ")
        return if(search.matches(once)||pick.matches(once)||named.matches(once)||
            buffering.matches(once)||change.matches(once)||quality.matches(once)||seek.matches(once))once else words
    }
    // A well-formed search can only display results. Do not treat it like a
    // playback, close or selection command when scoring the transcript.
    fun searchOnly(text:String):Boolean {
        val step=parse(text)
        if(step!=null)return step is Search&&!step.closeStremio
        val request=MediaRules.parse(text)?:return false
        return !request.play&&!request.confirmAppName&&valid(MediaRules.normalized(request.query))
    }
    fun parse(text:String):Step? {
        if(text.length>250||text.any{it.isISOControl()||it in "/;=<>@"})return null
        val words=singleRequest(MediaRules.normalized(ContinuousVoice.clean(text))).replace(prefix,"")
        search.matchEntire(words)?.groupValues?.let { g->
            val close=g[1].isNotEmpty()
            if(close&&g[3].isEmpty()||!valid(g[4])||Regex("""\b(?:on|in) (?:stremio|netflix|youtube|you tube)\b""").containsMatchIn(g[4]))return null
            return Search(g[4],close,g[3].isEmpty())
        }
        if(buffering.matches(words)||change.matches(words))return Faster()
        quality.matchEntire(words)?.let{return Faster(it.groupValues[1].toInt())}
        seek.matchEntire(words)?.groupValues?.let{g->
            val n=g[2].toIntOrNull()?:mapOf("one" to 1,"two" to 2,"ten" to 10,"twenty" to 20,"thirty" to 30,"sixty" to 60)[g[2]]?:return null
            if(n !in 1..600)return null
            val seconds=n*if(g[3].startsWith("minute"))60 else 1
            if(seconds>600)return null
            return Seek(if(g[1].endsWith("forward"))seconds else -seconds)
        }
        pick.matchEntire(words)?.let{
            val value=it.groupValues[1]
            val i=value.toIntOrNull()?.takeIf{n->n in 1..10}?.minus(1)?:order.indexOf(value)
            if(i>=0)return Pick(index=i)
        }
        named.matchEntire(words)?.groupValues?.get(1)?.takeIf(::valid)?.let{return Pick(title=it)}
        return null
    }
    fun choose(titles:List<String>,step:Pick):Int? {
        step.index?.let{return it.takeIf{n->n in titles.indices}}
        val needle=MediaRules.normalized(step.title?:return null)
        if(!valid(needle))return null
        val keys=titles.map(MediaRules::normalized)
        val exact=keys.indices.filter{keys[it]==needle}
        return if(exact.isNotEmpty())exact.singleOrNull() else keys.indices.singleOrNull{" $needle " in " "+keys[it]+" "}
    }
}
