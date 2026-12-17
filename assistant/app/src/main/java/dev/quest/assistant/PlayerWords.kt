package dev.quest.assistant

import java.util.Locale

internal enum class TrackKind(val title:String){AUDIO("Audio tracks"),SUBS("Subtitles")}
internal enum class PlayerOp {SHOW,OPEN,LIST,CURRENT,SET,ASK,PICK,UP,DOWN,TOP,BOTTOM,PREV,NEXT,BACK,RETURN,HOME,EPISODES,OPTIONS,PAUSE,RESUME}
internal data class PlayerCommand(val op:PlayerOp,val kind:TrackKind?=null,val track:TrackSpec?=null,
    val other:TrackSpec?=null,val index:Int?=null,val choices:List<TrackSpec> = emptyList(),
    val testPrior:String?=null,val episodeTitle:String?=null,
    val menuPauseClock:StremioPlayer.Clock?=null):MediaConversation.Step

internal data class TrackSpec(val code:String,val variant:String=""){
    val label get()=when(code){
        "on","off","original"->code
        else->listOf(Locale.forLanguageTag(code).getDisplayLanguage(Locale.ENGLISH),variant).joinToString(" ").trim()
    }
    fun matches(text:String):Boolean {
        val row=read(text)?:return false
        if(code=="original")return row.variant=="original"||row.code=="original"
        return code==row.code&&(if(variant.isEmpty())row.variant in setOf("","original","dubbed") else variant==row.variant)
    }
    companion object {
        // Punctuation normalization drops '&'. Keep this qualifier together
        // even when a spoken request also joins audio and subtitles with 'and'.
        private val signsSongs=Regex("""\b(?:signs? (?:and )?songs?|songs? (?:and )?signs?)\b""")
        fun normalizeVariants(words:String)=signsSongs.replace(words,"signs songs")
        private val variants=listOf("signs songs","audio description","commentary","forced","sdh","original","dubbed","brazilian","portugal","latin american","spain","us","uk","traditional","simplified")
        private val names by lazy {
            buildMap<String,String>{
                for(code in Locale.getISOLanguages()){
                    val loc=Locale.forLanguageTag(code)
                    for(s in listOf(loc.getDisplayLanguage(Locale.ENGLISH),loc.getDisplayLanguage(loc))){
                        val key=MediaRules.normalized(s)
                        if(key.length>=3||key.any{it.code>127})put(key,code)
                    }
                }
                put("mandarin","zh");put("cantonese","yue");put("jap","ja")
            }
        }
        private val codes=mapOf("eng" to "en","jpn" to "ja","spa" to "es","deu" to "de","fra" to "fr","por" to "pt","ita" to "it","zho" to "zh")
        fun read(raw:String,spoken:Boolean=false):TrackSpec?{
            val text=normalizeVariants(MediaRules.normalized(raw))
            if(text in listOf("off","disabled","none","no subtitles"))return TrackSpec("off")
            if(text=="original"||text=="original audio")return TrackSpec("original")
            val qualifiers=variants.filter{" $text ".contains(" $it ")}
            if(qualifiers.size>1)return null
            val variant=qualifiers.singleOrNull().orEmpty()
            val base=" $text ".replace(" $variant "," ").trim()
            val code=names[base]?:codes[base]?:base.takeIf{it.length==2&&it in Locale.getISOLanguages()}
                ?:if(spoken)return null else base.split(" ").mapNotNull{names[it]?:codes[it]}.distinct().singleOrNull()?:return null
            return TrackSpec(code,if(variant=="signs songs")"signs and songs" else variant)
        }
    }
}

/** Keep detailed receipts on screen and automatic playback replies short.
 * Explicit Read, requested lists and narration still use their full text. */
internal object PlayerSpeech {
    const val TYPE_QUESTION="Which track type?"
    fun automatic(op:PlayerOp,result:MediaOutcome):String=when(result.evidence){
        MediaEvidence.MENU,MediaEvidence.MOVED,MediaEvidence.TRACK->if(result.menuPaused)"Playback paused." else ""
        MediaEvidence.RESUMED->""
        MediaEvidence.PAUSED->"Paused."
        MediaEvidence.STOPPED->"Stopped."
        MediaEvidence.INTERRUPTED->"Interrupted."
        MediaEvidence.OPTIONS->result.detail
        MediaEvidence.BOUNDARY->"List boundary."
        else->when{
            result.detail.endsWith("?")->result.detail.substringAfterLast(". ")
            op==PlayerOp.PAUSE||op==PlayerOp.RESUME->
                if(result.detail=="Close the track menu first.")"Close the menu first." else "Playback unconfirmed."
            op==PlayerOp.BACK||op==PlayerOp.RETURN->"Couldn't close menu."
            op==PlayerOp.SET||op==PlayerOp.PICK||op==PlayerOp.ASK->"Track unconfirmed."
            op==PlayerOp.OPEN||op==PlayerOp.SHOW->"Menu unconfirmed."
            else->"Couldn't verify."
        }
    }
}

internal object PlayerWords {
    private val prefix=Regex("^(?:(?:can you|could you|would you|please|now|just) )+")
    private val types="(?:subtitles?|captions?|audio tracks?|audio|voices?|soundtrack|dub|voice language|audio language|subtitle language)"
    private val choose=Regex("^(?:(?:change|set|switch|turn|choose|use|put|enable) )?(?:the )?($types) (?:to |in )?(.+)$")
    private val suffix=Regex("^(?:(?:switch to|change to|turn on|turn off|choose|enable|use|put on|set) )?(?:the )?(.+?) ($types)$")
    private val ask=Regex("^(?:what|which|list|show me)(?: are)?(?: the)? ($types)(?: languages?| options?| tracks?)?(?: are)?(?: available| there| do i have| can i use)?$")
    private val dismiss=Regex("^(?:close|dismiss|hide|exit) (?:the |this |that )?(subtitles?|captions?|audio tracks?|audio(?= (?:menu|picker|list|panel)$))(?: menu| picker| list| panel)?$")
    private val opened=Regex("^(?:(?:open|show|go to) )?(?:the )?($types)(?: menu)?$")
    private fun kind(t:String)=if(t.startsWith("sub")||t.startsWith("caption"))TrackKind.SUBS else TrackKind.AUDIO
    private fun set(t:String,s:String):PlayerCommand?{
        val k=kind(t)
        val spec=if(s=="on")TrackSpec("on") else TrackSpec.read(s,true)?:return null
        if(k==TrackKind.AUDIO&&spec.code in setOf("on","off"))return null
        return PlayerCommand(PlayerOp.SET,k,spec)
    }
    private fun track(w:String):PlayerCommand? {
        choose.matchEntire(w)?.let{return set(it.groupValues[1],it.groupValues[2])}
        suffix.matchEntire(w)?.let{return set(it.groupValues[2],it.groupValues[1])}
        return null
    }
    fun parse(text:String):PlayerCommand? {
        if(text.length !in 1..150||text.any{it.isISOControl()||it in "\"“”;/@<>="}||text.trim().startsWith("'"))return null
        val w=TrackSpec.normalizeVariants(MediaRules.normalized(ContinuousVoice.clean(text))).replace(prefix,"").removeSuffix(" please")
        dismiss.matchEntire(w)?.let{return PlayerCommand(PlayerOp.BACK,kind(it.groupValues[1]))}
        val op=when(w){
            "play","play it","play the video","play the episode","continue"->PlayerOp.RESUME
            "menu","player menu","show controls","show the controls","show the player menu","open the player menu","show player controls","open menu","show menu","open the menu"->PlayerOp.SHOW
            "open more options","more options","open player options"->PlayerOp.OPTIONS
            "main menu","go to the main menu","go to stremio s main menu","go to stremio home","open stremio main menu","go to main menu"->PlayerOp.HOME
            "episode list","back to the episode list","show the episode list","go to the episode list"->PlayerOp.EPISODES
            "close this menu","close that menu","go back to the video","go back to video","close menu","close the menu","dismiss menu","dismiss this menu","dismiss the menu"->PlayerOp.BACK
            "back to the video","back to video","return to the video","hide controls"->PlayerOp.RETURN
            "scroll up","page up","a page up","scroll up a page"->PlayerOp.UP
            "scroll down","page down","a page down","scroll down a page"->PlayerOp.DOWN
            "scroll to top","scroll to the top"->PlayerOp.TOP
            "scroll to bottom","scroll to the bottom"->PlayerOp.BOTTOM
            "move up","move up one"->PlayerOp.PREV
            "move down","move down one"->PlayerOp.NEXT
            "select this","select that","select highlighted"->PlayerOp.PICK
            "turn subtitles back on","turn on subtitles","turn on captions","enable captions","enable subtitles"->return set("subtitles","on")
            "turn off subtitles","turn off the subtitles","turn the subtitles off","turn off captions","disable captions","disable subtitles","no subtitles"->return set("subtitles","off")
            "turn them back on","turn them on"->return PlayerCommand(PlayerOp.SET,track=TrackSpec("on"))
            else->null
        }
        if(op!=null)return PlayerCommand(op)
        opened.matchEntire(w)?.let{return PlayerCommand(PlayerOp.OPEN,kind(it.groupValues[1]))}
        ask.matchEntire(w)?.let{return PlayerCommand(PlayerOp.LIST,kind(it.groupValues[1]))}
        Regex("^(?:what is the current|which|current) ($types)(?: is selected| are selected)?$").matchEntire(w)?.let{
            return PlayerCommand(PlayerOp.CURRENT,kind(it.groupValues[1]))
        }
        val parts=w.split(Regex(" (?:with|and) "))
        if(parts.size==2){
            val a=track(parts[0])?:return null
            val b=track(parts[1])?:return null
            if(a.kind==b.kind)return null
            return if(a.kind==TrackKind.AUDIO)a.copy(other=b.track) else b.copy(other=a.track)
        }
        track(w)?.let{return it}
        Regex("^(?:switch to|change to|choose|select) (.+)$").matchEntire(w)?.let{
            return PlayerCommand(PlayerOp.ASK,track=TrackSpec.read(it.groupValues[1],true)?:return null)
        }
        return null
    }
}
