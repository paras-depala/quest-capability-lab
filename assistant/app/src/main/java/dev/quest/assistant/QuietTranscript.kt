package dev.quest.assistant

internal data class QuietTranscript(val text:String,val confidence:Float,val noSpeech:Float,val recoveredTrack:PlayerCommand?=null) {
    fun usableForPrompt()=text.isNotBlank()&&text.length<=4000&&confidence.isFinite()&&noSpeech.isFinite()&&confidence>=.50f&&noSpeech<=.70f
    fun usableForControl()=usableForPrompt()&&confidence>=.80f&&noSpeech<=.45f
}
