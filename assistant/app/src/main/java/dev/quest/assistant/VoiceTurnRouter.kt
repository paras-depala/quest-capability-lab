package dev.quest.assistant

/** Local commands and conversation submission are deliberately different trust levels. */
internal sealed class VoiceTurn {
    data class Control(val command:UiSpeech):VoiceTurn()
    data class Media(val text:String,val request:MediaRequest,val reviewFirst:Boolean=false):VoiceTurn()
    data class Prompt(val text:String):VoiceTurn()
    data class Ignored(val reason:String):VoiceTurn()
}
/** The lower score is scoped to a fixed, local grammar. It cannot authorize a generic click,
 * permission change, approval, payment, prompt or model tool. */
internal object RoutineControls {
    fun clear(value: QuietTranscript, media: Boolean) =
        value.confidence in .45f..1f && value.noSpeech in 0f..(if (media) .35f else .45f) &&
            value.recoveredTrack == null

    fun mediaAction(text: String) = PlayerWindowRequest.parse(text) != null || MediaLaunch.parse(text) != null

    fun retain(value: QuietTranscript?, media: Boolean) =
        value != null && clear(value, media) && (mediaAction(value.text) || SpeechMode.command(value.text)!=null)

    fun local(command: UiSpeech) = when (command.verb) {
        "up", "down", "top", "bottom", "read", "help", "calibrate", "open media" -> true
        "click" -> command.target in setOf("Work avatar", "Chat avatar", "Back to avatars",
            "Room", "Room controls", "Conversation", "Bring avatars into view", "Stop avatar movement",
            "Open room setup", HeadsetAcceptance.TITLE) || PanelRoute.from(command)?.let {
                it !in setOf(PanelRoute.SAVE, PanelRoute.DOWNLOAD, PanelRoute.OFFICIAL,
                    PanelRoute.GPTS, PanelRoute.IMAGES, PanelRoute.CODEX)
            } == true
        else -> false
    }
}

internal object VoiceTurnRouter {
    // Reject fragments of the spoken answer before any control or submission.
    fun echo(text:String,reply:String):Boolean {
        val words=MediaRules.normalized(text)
        if(words.isBlank())return true
        val spoken=" "+MediaRules.normalized(reply)+" "
        if(" $words " in spoken)return true
        val tokens=words.split(" ")
        if(tokens.size<4)return false
        return tokens.zipWithNext().count{(a,b)->" $a $b " in spoken}*4 >= (tokens.size-1)*3
    }

    fun route(value:QuietTranscript?,modal:Boolean,busy:Boolean,conversation:Boolean,
              interruptOnly:Boolean=false,media:Boolean=false):VoiceTurn {
        AbortWords.recognized(value)?.let{return VoiceTurn.Control(it)}
        if(interruptOnly||busy)return VoiceTurn.Ignored("Listening only for Stop or Abort while the assistant is working or speaking.")
        if(value==null)return VoiceTurn.Ignored("No clear speech recognized.")
        if(AbortWords.command(value.text)!=null)return VoiceTurn.Ignored("Stop command unclear; please repeat.")
        val text=value.text.trim()
        val clear=RoutineControls.clear(value,media)
        val weak=VoiceTurn.Ignored(if(value.noSpeech>(if(media).35f else .45f))
            "Too little speech detected. Try again closer to the microphone."
            else "I couldn't make out the command. Please repeat it.")
        if(!modal)SpeechMode.command(text)?.let { return if(clear)VoiceTurn.Control(it) else weak }
        if(!modal&&PlayerWindowRequest.parse(text)!=null)
            return if(clear)VoiceTurn.Prompt(text) else weak
        // Exact app labels (e.g. "Headset controls") precede the broader
        // system-settings grammar. An active dialog keeps its own controls.
        if(!modal)PanelRoute.spoken(text)?.let {
            return if(clear)VoiceTurn.Control(it) else weak
        }
        // The panel reparses this exact text before any conversation fallback.
        // Keep a failed headset request out of every other command path.
        if(!modal&&QuestCommand.parse(text)!=null){
            return if(QuestControl.spoken(value,media)!=null)VoiceTurn.Prompt(text)
                else VoiceTurn.Ignored("Too little speech detected.")
        }
        val control=VoiceUiWords.natural(text,modal)
        if(control!=null&&!modal&&RoutineControls.local(control))
            return if(clear)VoiceTurn.Control(control) else weak
        if(!value.usableForPrompt())return VoiceTurn.Ignored(
            if(value.noSpeech>.70f)"Too little speech detected. Wait for Listening, then speak."
            else "I couldn't make out the words. Please try again.")
        val key=VoiceUiWords.key(text)
        // Approval words outside a pending approval do not become prompts.
        if(ApprovalWords.decisionPhrase(text)||key in setOf("approve","deny","approved","denied"))return VoiceTurn.Ignored("No approval is pending.")
        // An indirect navigation request may need the settings-only model tool.
        // It cannot grant conversational speech the local command exception.
        if(!modal&&QuestSettingsTool.pages(text).isNotEmpty()){
            return if(QuestControl.settingsPrompt(value,media))VoiceTurn.Prompt(text)
                else VoiceTurn.Ignored("I couldn’t tell which page you wanted.")
        }
        if(control!=null){
            if(!value.usableForControl()||value.confidence>1f||value.noSpeech<0f)
                return VoiceTurn.Ignored("I need clearer speech for this control. Please repeat it.")
            return VoiceTurn.Control(control)
        }
        if(modal)return VoiceTurn.Ignored("A menu is open. Say a control label, or say Assistant help.")
        if(MediaConversation.control(text)!=null&&conversation&&value.usableForControl())return VoiceTurn.Prompt(text)
        if(MediaRules.playbackCommand(text)!=null){
            return if(value.usableForControl()) VoiceTurn.Control(UiSpeech("playback help"))
                else VoiceTurn.Ignored("Playback command recognition uncertain; please repeat.")
        }
        val explicit=MediaConversation.parse(text)
        if(explicit is MediaConversation.Resize){
            return if(value.usableForControl())VoiceTurn.Prompt(text)
                else VoiceTurn.Ignored("Window command unclear.")
        }
        if(explicit is MediaConversation.Search&&!explicit.contextual&&!explicit.closeStremio){
            val request=MediaRules.parse(text)
            if(request==null||MediaRules.normalized(request.query)!=explicit.query)
                return VoiceTurn.Media(text,MediaRequest(MediaApp.YOUTUBE,explicit.query,false,true))
        }
        MediaRules.parse(text)?.let { request ->
            return when {
                value.usableForControl()||!request.play&&MediaConversation.searchOnly(text) -> VoiceTurn.Media(text,request)
                request.app==MediaApp.STREMIO&&request.episode is EpisodeSelection.Exact ->
                    VoiceTurn.Media(text,request,reviewFirst=true)
                else -> VoiceTurn.Ignored("I couldn't confirm the playback request.")
            }
        }
        if(!conversation)return VoiceTurn.Ignored("Open the assistant panel to converse.")
        if(key.isBlank())return VoiceTurn.Ignored("No clear speech recognized.")
        return VoiceTurn.Prompt(text)
    }
}
