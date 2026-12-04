package dev.quest.assistant

/** Local commands and conversation submission are deliberately different trust levels. */
internal sealed class VoiceTurn {
    data class Control(val command:UiSpeech):VoiceTurn()
    data class Prompt(val text:String):VoiceTurn()
    data class Ignored(val reason:String):VoiceTurn()
}
internal object VoiceTurnRouter {
    fun route(value:QuietTranscript?,modal:Boolean,busy:Boolean,conversation:Boolean):VoiceTurn {
        if(value==null)return VoiceTurn.Ignored("No clear speech recognized.")
        val text=value.text.trim()
        if(!value.usableForPrompt())return VoiceTurn.Ignored("Speech unclear; please repeat.")
        val key=VoiceUiWords.key(text)
        // Approval words outside a pending approval do not become prompts.
        if(key in setOf("approve","deny","approved","denied"))return VoiceTurn.Ignored("No approval is pending.")
        val control=VoiceUiWords.natural(text,modal)
        if(control!=null){
            if(!value.usableForControl())return VoiceTurn.Ignored("Control recognition uncertain; please repeat.")
            if(busy&&control.verb !in setOf("stop","mute"))return VoiceTurn.Ignored("Agent is busy. Say Stop to cancel.")
            return VoiceTurn.Control(control)
        }
        if(modal)return VoiceTurn.Ignored("A menu is open. Say a control label, or say Assistant help.")
        if(busy)return VoiceTurn.Ignored("Agent is busy. Say Stop to cancel.")
        if(!conversation)return VoiceTurn.Ignored("Open the assistant panel to converse.")
        if(key.isBlank())return VoiceTurn.Ignored("No clear speech recognized.")
        return VoiceTurn.Prompt(text)
    }
}
