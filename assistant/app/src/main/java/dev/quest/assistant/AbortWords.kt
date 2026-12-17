package dev.quest.assistant

/** Exact cancellation phrases only. Cancelling can never authorize an action. */
internal object AbortWords {
    private val stops=setOf("abort","stop","cancel","abort request","abort the request",
        "cancel request","cancel the request","stop talking","stop speaking","stop responding",
        "stop response","stop the response","stop please","please stop","please abort",
        "abort please","cancel please","please cancel","stop now","abort now","cancel now",
        "stop everything","please stop everything")
    private val mutes=setOf("mute rosie","stop listening","please stop listening","stop listening please","turn off voice mode","stop voice mode","turn off background voice")
    fun command(text:String):UiSpeech? {
        var key=VoiceUiWords.key(text)
        for(prefix in listOf("hey rosie ","rosie ","hey quest assistant ","hey assistant ","quest assistant ","assistant ")){
            if(key.startsWith(prefix)){key=key.removePrefix(prefix);break}
        }
        return when(key){
            in stops->UiSpeech("stop")
            in mutes->UiSpeech("mute")
            else->null
        }
    }
    fun recognized(value:QuietTranscript?):UiSpeech?{
        if(value==null||!value.confidence.isFinite()||!value.noSpeech.isFinite()||
            value.confidence<.35f||value.confidence>1f||value.noSpeech<0f||value.noSpeech>.80f)return null
        return command(value.text)
    }
}
