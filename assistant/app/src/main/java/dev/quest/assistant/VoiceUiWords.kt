package dev.quest.assistant

import java.util.Locale

internal data class UiSpeech(val verb:String,val target:String="",val value:String="")
internal object VoiceUiWords{
    private val acceptanceCommand=Regex("(?:(?:hey )?(?:quest )?assistant )?(?:(?:please )?(?:open|show) (?:the )?)?acceptance checks")
    fun key(s:String)=s.lowercase(Locale.ROOT).replace(Regex("[^\\p{L}\\p{N}]+")," ").trim()
    fun opensAcceptanceChecks(s:String)=acceptanceCommand.matches(key(s))
    fun parse(s:String):UiSpeech?{
        val raw=s.trim().trimEnd('.','!','?').trim()
        val prefix=Regex("^(?:hey\\s+)?(?:quest\\s+)?assistant\\s*[, :]?\\s+",RegexOption.IGNORE_CASE).find(raw)?:return null
        val command=raw.substring(prefix.range.last+1).trim()
        if(command.isBlank()||command.length>4000)return null
        val lower=command.lowercase(Locale.ROOT)
        val fixed=mapOf("speak" to "speak","ask" to "speak","dictate" to "speak","start dictation" to "speak","help" to "help","list controls" to "help","send" to "send","stop" to "stop","abort" to "stop","back" to "back","close" to "back","cancel" to "back","stop listening" to "mute","read reply" to "read","clear draft" to "clear","scroll up" to "up","scroll down" to "down","scroll to top" to "top","scroll to bottom" to "bottom")
        fixed[lower]?.let{return UiSpeech(it)}
        for(verb in listOf("click","press","open","check","uncheck","hold","ask","dictate","draft","choose","type")){
            if(!lower.startsWith("$verb "))continue
            val arg=command.substring(verb.length+1).trim()
            if(arg.isBlank())return null
            if(verb in setOf("type","choose")){
                val split=Regex("\\s+to\\s+",RegexOption.IGNORE_CASE).find(arg)
                if(split!=null){
                    val name=arg.substring(0,split.range.first).trim();val value=arg.substring(split.range.last+1).trim()
                    if(name.isBlank()||value.isBlank())return null
                    return UiSpeech(verb,name,value)
                }
                if(verb=="type")return null
            }
            return UiSpeech(if(verb in setOf("press","open"))"click" else verb,arg)
        }
        return null
    }
    fun natural(s:String,modal:Boolean):UiSpeech?{
        AbortWords.command(s)?.let{return it}
        if(opensAcceptanceChecks(s))return UiSpeech("click",HeadsetAcceptance.TITLE)
        // Resolve addressed launches before "Assistant open X" becomes a UI click.
        MediaLaunch.parse(s)?.let {
            if(modal)return null
            return it.command()
        }
        if(!modal)PanelRoute.spoken(s)?.let{return it}
        parse(s)?.let{return it}
        val k=key(s)
        if(modal&&k in setOf("discover stremio actions","export stremio actions"))return UiSpeech("click",k)
        val fixed=mapOf(
            "stop listening" to UiSpeech("mute"), "turn off voice mode" to UiSpeech("mute"),
            "stop voice mode" to UiSpeech("mute"), "stop" to UiSpeech("stop"),
            "cancel" to UiSpeech("stop"), "repeat" to UiSpeech("read"),
            "read reply" to UiSpeech("read"), "help" to UiSpeech("help"),
            "scroll up" to UiSpeech("up"), "scroll down" to UiSpeech("down"),
            "go back" to UiSpeech("back"), "close dialog" to UiSpeech("back"),
            "calibrate my voice" to UiSpeech("calibrate"),
            "calibrate voice" to UiSpeech("calibrate"),
            "voice setup" to UiSpeech("calibrate"),
            "open settings" to UiSpeech("click","Settings"),
            "open permissions" to UiSpeech("click","Permissions"),
            "show permissions" to UiSpeech("click","Permissions"),
            "open account" to UiSpeech("click","Account"),
            "run automatic checks" to UiSpeech("click","Run automatic checks"),
            "open shizuku connection" to UiSpeech("click","Shizuku connection"),
            "shizuku connection" to UiSpeech("click","Shizuku connection"),
            "new chat" to UiSpeech("click","New chat"),
            "start a new chat" to UiSpeech("click","New chat"),
            "switch to work avatar" to UiSpeech("click","Work avatar"),
            "switch to chat avatar" to UiSpeech("click","Chat avatar"),
            "switch to work" to UiSpeech("click","Work avatar"),
            "switch to chat" to UiSpeech("click","Chat avatar"),
            "back to avatars" to UiSpeech("click","Back to avatars"),
            "return to avatars" to UiSpeech("click","Back to avatars"),
            "open room" to UiSpeech("click","Room"),
            "show room controls" to UiSpeech("click","Room controls"),
            "open room controls" to UiSpeech("click","Room controls"),
            "open conversation" to UiSpeech("click","Conversation"),
            "show conversation" to UiSpeech("click","Conversation"),
            "bring avatars into view" to UiSpeech("click","Bring avatars into view"),
            "stop avatar movement" to UiSpeech("click","Stop avatar movement"),
            "open room setup" to UiSpeech("click","Open room setup"),
            "load room geometry" to UiSpeech("click","Load room geometry"))
        fixed[k]?.let{return it}
        // In app-owned menus, natural label commands are local, not AI prompts.
        if(modal)return parse("Assistant "+s)
        return null
    }
    fun consensus(rows:List<String>,scores:FloatArray?):UiSpeech?{
        val first=rows.firstOrNull()?.let(::parse)?:return null
        val confidence=scores?.firstOrNull()
        if(confidence!=null&&(!confidence.isFinite()||(confidence>=0f&&confidence<.80f)))return null
        if(rows.any{parse(it)?.let{c->c.verb==first.verb&&key(c.target)==key(first.target)&&c.value==first.value}!=true})return null
        return first
    }
}
