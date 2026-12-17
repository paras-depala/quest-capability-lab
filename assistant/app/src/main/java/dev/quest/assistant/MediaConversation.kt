package dev.quest.assistant

/** Explicit follow-ups for the active media session. No result text is sent to a model. */
internal object MediaConversation {
    sealed interface Step
    data class Resize(val request:PanelResizeRequest):Step
    data class Search(val query:String,val closeStremio:Boolean=false,val contextual:Boolean=false):Step
    data class Pick(val index:Int?=null,val title:String?=null,val back:Boolean=false,val another:Boolean=false):Step
    data class Faster(val ceiling:Int?=null):Step
    data class Seek(val seconds:Int):Step
    private val prefix=Regex("""^(?:(?:please|can you|could you|would you|will you|now|actually|just) )+""")
    private val split=Regex("""\b(?:and then|then|and|or) (?:search|play|open|install|launch|close|select|go|buy|send|delete|stop|find|watch)\b""")
    private val search=Regex("""^(close (?:stremio|streamio|stromio)(?: (?:2|two) ?d)? (?:and then |then |and ))?(go back (?:and |then )?)?(?:search|look)(?: (?:on )?(you ?tube))? for (.+?)(?: instead)?$""")
    private val order=listOf("first","second","third","fourth","fifth","sixth","seventh","eighth","ninth","tenth")
    private val numbers=listOf("one","two","three","four","five","six","seven","eight","nine","ten")
    private val pick=Regex("""^(?:go back and )?(?:play|select|choose|open|switch to|change to|put on|show me|pick) (?:the )?(?:(?:video|result) )?(?:number )?(\w+)(?: one| video| result)?$""")
    private val named=Regex("""^(?:go back and )?(?:(?:play|select|choose|open|switch to|change to|pick) )?(?:the )?(?:one|video|result) (?:with (?:the )?(?:title )?|called |titled )(.+?)(?: in (?:the |its )?title)?$""")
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
    object Next:Step
    data class Control(val value:PlaybackControl):Step
    private val quoted=Regex("""["“”]|^'|'$""")
    private fun words(text:String)=MediaRules.normalized(ContinuousVoice.clean(text)).replace(prefix,"").removeSuffix(" please")
    fun control(text:String):PlaybackControl? {
        if(quoted.containsMatchIn(text))return null
        val w=words(text)
        return when{
            Regex("""(?:pause|hold)(?: the)? (?:it|that|video|movie|episode|playback|media)|pause(?: pause)?""").matches(w)->PlaybackControl.PAUSE
            Regex("""(?:unpause|resume|continue|play)(?: the)? (?:it|that|video|movie|episode|playback|media)|resume(?: resume)?|unpause|carry on|keep playing|continue playing""").matches(w)&&!w.startsWith("play ")->PlaybackControl.RESUME
            else->null
        }
    }
    // The model may confirm one grounded interpretation, never invent arguments.
    fun proposal(text:String):Pair<String,Step>? {
        if(quoted.containsMatchIn(text)||text.length>250)return null
        val w=words(text)
        if(w in setOf("bring up the player controls","show me the playback controls"))
            return "player_controls" to PlayerCommand(PlayerOp.SHOW)
        if(w=="show me the available dubs")return "audio_choices" to PlayerCommand(PlayerOp.LIST,TrackKind.AUDIO)
        val canonical=when{
            w in setOf("freeze the video","hold on a second","put this on hold","stop the video for a moment")->"pause"
            w in setOf("let it roll","get it playing again","start it up again","carry on watching")->"resume"
            w in setOf("take me back to the results","return to my results")->"go back"
            w in setOf("put the next episode on","move on to the next episode")->return "next_episode" to Next
            w in setOf("this stream keeps freezing","this link is too slow")->"try a faster stream"
            w.startsWith("take it back ")->"rewind "+w.removePrefix("take it back ")
            w.startsWith("pull up results for ")->"search youtube for "+w.removePrefix("pull up results for ")
            w.startsWith("put on the ")->"select the "+w.removePrefix("put on the ")
            else->return null
        }
        val action=parse(canonical)?:return null
        return (when(action){
            is Control->action.value.name.lowercase()
            is Pick->if(action.back)"back" else "select"
            is Search->"search"
            is Faster->"replace_stream"
            is Seek->"seek"
            else->return null
        }) to action
    }
    fun parse(text:String):Step? {
        if(text.length>250||text.any{it.isISOControl()||it in "/;=<>@"})return null
        if(quoted.containsMatchIn(text))return null
        PanelResizeRequest.parse(text)?.let{return Resize(it)}
        control(text)?.let{return Control(it)}
        PlayerWords.parse(text)?.let{return it}
        val words=singleRequest(words(text))
        if(words in setOf("play another one","another one","switch to another one","try another video","play another video"))return Pick(another=true)
        if(words in setOf("go back","go back please","go back a page","back","back to results","return to results","return to the results","back to the results","go back to the results","show the results again"))return Pick(back=true)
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
        pick.matchEntire(words.removeSuffix(" instead"))?.let{
            val value=it.groupValues[1]
            val numeric=Regex("""([1-9]|10)(?:st|nd|rd|th)?""").matchEntire(value)?.groupValues?.get(1)?.toInt()
            val i=when{
                numeric!=null->numeric-1
                value in order->order.indexOf(value)
                Regex("""\b(?:number|video|result) $value$""").containsMatchIn(words.removeSuffix(" instead"))->numbers.indexOf(value)
                else->-1
            }
            if(i>=0)return Pick(index=i)
        }
        named.matchEntire(words)?.groupValues?.get(1)?.takeIf(::valid)?.let{return Pick(title=it)}
        return null
    }
    // Local test fixture. Use a unique excerpt, never expose its content to the model or log.
    fun testTitlePick(titles:List<String>,index:Int):Pick? {
        val tokens=MediaRules.normalized(titles.getOrNull(index)?:return null).split(" ")
        for(n in listOf(2,3,4,1)){
            if(n>=tokens.size)continue
            for(part in tokens.windowed(n)){
                val phrase=part.joinToString(" ")
                val pick=parse("Play the one with $phrase in the title") as? Pick?:continue
                if(pick.title==phrase&&choose(titles,pick)==index)return pick
            }
        }
        return null
    }

    fun restore(original:List<Pair<String,String>>,current:List<Pair<String,String>>,pick:Pick):Int? {
        val index=choose(original.map{it.first},pick)?:return null
        if(original==current)return index
        val wanted=original[index]
        if(wanted.second.isBlank())return null
        return current.indices.singleOrNull{current[it]==wanted}
    }
    fun choose(titles:List<String>,step:Pick):Int? {
        step.index?.let{return it.takeIf{n->n in titles.indices&&titles.count{title->MediaRules.normalized(title)==MediaRules.normalized(titles[n])}==1}}
        val needle=MediaRules.normalized(step.title?:return null)
        if(!valid(needle))return null
        val keys=titles.map(MediaRules::normalized)
        val exact=keys.indices.filter{keys[it]==needle}
        return if(exact.isNotEmpty())exact.singleOrNull() else keys.indices.singleOrNull{" $needle " in " "+keys[it]+" "}
    }
}
