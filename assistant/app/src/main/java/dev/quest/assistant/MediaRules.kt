package dev.quest.assistant

import java.util.Locale

internal enum class MediaApp(val title:String,val packages:List<String>,private val launcherLabels:Set<String>){
    YOUTUBE("YouTube",listOf("com.google.android.apps.youtube.vr.oculus","com.google.android.youtube.vr",
        "com.google.android.youtube","com.google.android.youtube.tv"),setOf("youtube","youtubevr")),
    STREMIO("Stremio",listOf("com.stremio.twod"),setOf("stremio","stremio2d")),
    NETFLIX("Netflix",listOf("com.netflix.mediaclient","com.netflix.ninja"),setOf("netflix"));

    companion object {
        // The same exact package gates launcher selection, deep links and player binding.
        val STREMIO_2D_PACKAGE: String get() = STREMIO.packages.single()
    }

    fun recognizableLabel(label:String)=InstalledAppSearch.normalized(label) in launcherLabels

    val missingLauncherDetail:String get()=if(this==NETFLIX)
        "No supported native Netflix launcher is visible. Netflix supports Quest through Meta Quest Browser."
    else "Android did not expose a supported native "+title+" launcher."
}
internal data class PlayerIdentity(val series:StremioSeries,val episode:StremioEpisode?)
internal data class MediaRequest(val app:MediaApp,val query:String,val play:Boolean,val topic:Boolean,
                                 val episode:EpisodeSelection?=null,val stremio2DOnly:Boolean=app==MediaApp.STREMIO,
                                 val confirmAppName:Boolean=false,val youtube:YouTubeTool.Target?=null,
                                 val pick:MediaConversation.Pick?=null,val recovery:StreamRecovery?=null,
                                 val seekSeconds:Int?=null,val contextWindow:Int?=null,
                                 val identity:PlayerIdentity?=null,val transition:String="")
internal enum class MediaEvidence { UNVERIFIED, MATCHING_RESULTS, PLAYER_CONTROL, PAUSED, RESUMED, STOPPED, INTERRUPTED, MENU, TRACK, MOVED, BOUNDARY, OPTIONS }
internal data class MediaOutcome(val detail:String,val evidence:MediaEvidence=MediaEvidence.UNVERIFIED,
                                 val player:PlaybackTarget?=null,val searchObserved:Boolean=false,
                                 val episode:StremioEpisodeCursor?=null,val moviePlaying:Boolean=false,val clock:StremioPlayer.Clock?=null,val subtitle:TrackSpec?=null,
                                 val menuPaused:Boolean=false,val choices:List<TrackSpec> = emptyList()){
    val episodePlaying get()=(episode!=null||moviePlaying||player?.app==MediaApp.YOUTUBE) && evidence==MediaEvidence.PLAYER_CONTROL
}
internal data class PlaybackTarget(val app:MediaApp,val packageName:String,val windowId:Int)
internal enum class PlaybackControl(val title:String,val visibleTitle:String) {
    PAUSE("Pause","Pause"), RESUME("Resume","Play or Resume");
    fun opposite()=if(this==PAUSE)RESUME else PAUSE
}
internal object MediaRules{
    // Recognize speech variants only in the app slot. Titles and installed package labels stay literal.
    private const val TWO_D = """[\s-]*(?:2|two)\s*d"""
    private const val STREMIO_NAME = """(?:stremio|stromio|streamio)(?:$TWO_D)?"""
    // Other vowel substitutions need both an explicit 2D target and a specific episode.
    private const val SPOKEN_2D = """str(?:ea|[aeiou])m[iuy]o$TWO_D"""
    private const val APP_NAME = """(?:youtube|$STREMIO_NAME|netflix)"""
    private val barePlay=Regex("""^(?:please\s+)?play\s+(.+)$""",RegexOption.IGNORE_CASE)
    private val namedDestination=Regex("""\b(?:on|in)\s+(?:netflix|youtube|stremio|streamio|stromio)\b""",RegexOption.IGNORE_CASE)
    private val stremioName=Regex(STREMIO_NAME,RegexOption.IGNORE_CASE)
    private val commands=Regex("""^(?:please\s+)?(play|find|search\s+for)\s+(.+?)\s+(?:on|in)\s+($APP_NAME|$SPOKEN_2D)[.!?]?$""",RegexOption.IGNORE_CASE)
    private val search=Regex("""^(?:please\s+)?search\s+($APP_NAME)\s+for\s+(.+?)[.!?]?$""",RegexOption.IGNORE_CASE)
    private val assistantPrefix=Regex("""^(?:hey\s+)?(?:quest\s+)?assistant[, :]?\s+""",RegexOption.IGNORE_CASE)
    private val topic=Regex("""^(?:a\s+)?(?:video|film|movie)\s+about\s+(?:the\s+)?(.+)$""",RegexOption.IGNORE_CASE)
    private val separators=Regex("""[^\p{L}\p{N}]+""")
    fun normalized(s:String)=s.lowercase(Locale.ROOT).replace(separators," ").trim()
    fun parse(text:String):MediaRequest?{
        val cleaned=text.trim().replace(assistantPrefix,"")
        if(StremioEpisodeRules.nextCommand(cleaned))
            return MediaRequest(MediaApp.STREMIO,"",play=true,topic=false,episode=EpisodeSelection.Next)
        MovieTool.local(cleaned)?.let{return it}
        val first=commands.matchEntire(cleaned)
        val second=if(first==null)search.matchEntire(cleaned) else null
        if(first==null&&second==null){
            if(!barePlay.matches(cleaned))EpisodeTool.local(cleaned)?.let{return it}
            // An exact episode is a local command even without an app suffix.
            // Never claim an explicit destination belonging to another player.
            val raw=barePlay.matchEntire(cleaned)?.groupValues?.get(1)?.trimEnd('.', '!', '?')?:return null
            if(raw.length>160||raw.any{it.isISOControl()}||unsafe(raw)||namedDestination.containsMatchIn(raw)||
                Regex("""\b(?:then|after that)\b""",RegexOption.IGNORE_CASE).containsMatchIn(raw))return null
            val (title,episode)=StremioEpisodeRules.parseTitle(raw)
            if(episode !is EpisodeSelection.Exact||normalized(title).length<2)return null
            return MediaRequest(MediaApp.STREMIO,title,true,false,episode,stremio2DOnly=true)
        }
        val verb=first?.groupValues?.get(1)?.lowercase(Locale.ROOT)?:"search"
        val appName=first?.groupValues?.get(3)?:second!!.groupValues[1]
        val app=when {
            appName.equals("youtube",true) -> MediaApp.YOUTUBE
            appName.equals("netflix",true) -> MediaApp.NETFLIX
            else -> MediaApp.STREMIO
        }
        val confirmAppName=app==MediaApp.STREMIO&&!stremioName.matches(appName)
        val raw=(first?.groupValues?.get(2)?:second!!.groupValues[2]).trim()
        val about=if(app==MediaApp.YOUTUBE)topic.matchEntire(raw) else null
        // A channel or unfinished reference needs interpretation before search.
        if(app==MediaApp.YOUTUBE&&verb=="play"&&about==null&&
            Regex("""\b(?:by|from|video|videos|something|that one)\b|['’]s\s""",RegexOption.IGNORE_CASE).containsMatchIn(raw))return null
        val query=(about?.groupValues?.get(1)?:raw).trim().trim('"').trim()
        if(query.length !in 2..160||query.any{it.isISOControl()}||normalized(query).isBlank())return null
        // Do not interpret compound tasks or account/payment commands as media titles.
        if(Regex("""\b(?:then|and then|after that)\b""",RegexOption.IGNORE_CASE).containsMatchIn(query))return null
        if(unsafe(query)||confirmAppName&&verb!="play")return null
        if(app==MediaApp.STREMIO&&verb=="play"){
            if(!confirmAppName&&normalized(query) in setOf("next episode","the next episode"))
                return MediaRequest(app,"",true,false,EpisodeSelection.Next)
            val (title,parsed)=StremioEpisodeRules.parseTitle(query.trimEnd(',', '.', ';', ' '))
            // Preserve exact local commands. A destination suffix can otherwise
            // turn a complete episode-first request into a missing-number reply.
            if(parsed !is EpisodeSelection.Exact && EpisodeTool.candidate(cleaned))return null
            val episode=if(parsed==EpisodeSelection.EarliestUnwatched && EpisodeTool.hasOrdinal(query))
                EpisodeSelection.Incomplete else parsed
            if(unsafe(title)||normalized(title).isBlank()||confirmAppName&&episode !is EpisodeSelection.Exact)return null
            return MediaRequest(app,title,play=true,topic=false,episode=episode,
                confirmAppName=confirmAppName)
        }
        return MediaRequest(app,query,verb=="play",about!=null)
    }
    private val sensitive=Regex("""\b(?:password|passcode|pin|sign in|log in|login|sign up|register|account settings|payments?|billing|credit card|debit card|purchases?|buy|rent|rental|subscribe|subscriptions?|upgrade|free trial|start trial|checkout|check out now|donate|donation|join membership|pay|paid plan|place order|renew membership|add funds|send money|transfer funds|top up|in app purchases?|sponsored|advertisement|ad choices)\b""")
    private val price=Regex("""(?:\p{Sc}\s*\d|\d\s*\p{Sc})""")
    private val camelCase=Regex("([a-z])([A-Z])")
    fun unsafe(label:String,id:String="")=price.containsMatchIn(label)||
        sensitive.containsMatchIn(normalized(label+" "+id.replace(camelCase,"$1 $2")))
    fun searchButton(label:String)=normalized(label) in setOf("search","search videos","search movies","search for videos","search for movies","search titles","search youtube","search stremio","search netflix","open search")
    fun sameSearchQuery(expected:String,observed:String?):Boolean =
        observed!=null && expected.trim().equals(observed.trim(),ignoreCase=true)

    fun submitSearchButton(label:String,query:String):Boolean{
        val key=normalized(label)
        return searchButton(label)&&key!="open search"||
            key in setOf("submit search","run search")||key=="search for "+normalized(query)
    }
    fun stremioSearchButtonId(id:String):Boolean{
        val name=id.substringAfterLast('/')
        if(name==id)return false
        return normalized(name.replace(camelCase,"$1 $2")) in
            setOf("search", "search button", "search icon", "action search", "menu search", "open search")
    }
    fun searchField(label:String,id:String)=normalized(label).split(' ').contains("search")||
        normalized(id).split(' ').any{it=="search"||it=="searchbox"||it=="searchquery"||it=="searchbar"}
    fun playButton(label:String)=normalized(label) in setOf("play","play movie","play video","watch","watch now","resume playback","resume")
    fun pauseButton(label:String)=normalized(label) in setOf("pause","pause video","pause playback")
    fun playbackCommand(text:String):PlaybackControl?=when(normalized(text)){
        "pause","pause playback","pause media" -> PlaybackControl.PAUSE
        "resume","resume playback","resume media" -> PlaybackControl.RESUME
        else -> null
    }
    fun playbackButton(label:String):PlaybackControl?=when(normalized(label)){
        "pause","pause playback","pause video" -> PlaybackControl.PAUSE
        "play","play video","play movie","resume","resume playback" -> PlaybackControl.RESUME
        else -> null
    }
    fun uniquePlaybackControl(pause:Int,resume:Int):PlaybackControl?=when{
        pause==1&&resume==0 -> PlaybackControl.PAUSE
        resume==1&&pause==0 -> PlaybackControl.RESUME
        else -> null
    }
    fun playerEvidence(label:String,id:String):Boolean{
        val words=normalized(id.replace(camelCase,"$1 $2")).split(' ')
        return words.any{it in setOf("player","playback","seekbar","timebar","exo")}||
            normalized(label) in setOf("playback position","seek","seek bar","video progress","closed captions","subtitles")
    }
    private val suggestionIds=Regex("""\b(?:suggestion|suggestions|autocomplete|history|recent|query suggestion)\b""")
    fun suggestion(id:String)=suggestionIds.containsMatchIn(normalized(id))
    fun matches(request:MediaRequest,label:String):Boolean {
        if(unsafe(label))return false
        val q=normalized(request.query);val candidate=normalized(label)
        if(q.isBlank()||candidate.isBlank())return false
        return candidate==q||(request.topic&&(" "+candidate+" ").contains(" "+q+" "))
    }
    private val timecode=Regex("""\b\d{1,2}:\d{2}(?::\d{2})?\b""")
    fun videoEvidence(label:String,id:String):Boolean=
        timecode.containsMatchIn(label)||
        normalized(id).split(' ').any{it in setOf("video","videos","thumbnail","result","watch")}
}
