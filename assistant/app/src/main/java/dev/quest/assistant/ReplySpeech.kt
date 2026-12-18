package dev.quest.assistant

/** Reply style changes presentation only, never microphone ownership or grants. */
internal enum class SpeechMode(val label:String,val description:String) {
    FULL("Full","Speak answers and action results."),
    SMART("Smart","Speak answers and problems. Keep successful controls quiet."),
    SILENT("Silent","Show replies as text. Say “Read your last response” to hear one.");

    fun next()=entries[(ordinal+1)%entries.size]
    fun automatic(enabled:Boolean,routine:Boolean)=enabled && when(this) {
        FULL->true
        SMART->!routine
        SILENT->false
    }

    companion object {
        fun restore(value:String?)=entries.firstOrNull{it.name==value}?:SMART
        private val address=Regex("""^(?:(?:hey |okay |ok )?(?:rosie|(?:quest )?assistant) )?(?:please )?""")

        // Exact commands only. Leave "stop talking" and "mute Rosie" with AbortWords.
        fun command(text:String):UiSpeech? {
            if(text.length !in 5..100 || text.any{it.isISOControl()||it=='"'||it=='“'||it=='”'})return null
            val key=VoiceUiWords.key(text).replaceFirst(address,"").removeSuffix(" please")
            val mode=when(key) {
                "stop talking back","silent replies","switch to silent voice","mute replies",
                "turn spoken replies off","turn off spoken replies","silent voice mode"->SILENT
                "turn spoken replies on","turn on spoken replies","full replies","unmute replies",
                "switch to full voice","full voice mode"->FULL
                "smart replies","switch to smart voice","smart voice mode",
                "stay silent while i m watching something","stay silent while im watching something",
                "stay silent while i am watching something"->SMART
                "read your last response","read your last reply","read the last response"->return UiSpeech("read")
                else->return null
            }
            return UiSpeech("reply mode",mode.name)
        }

        fun routine(evidence:MediaEvidence)=when(evidence) {
            MediaEvidence.PLAYER_CONTROL,MediaEvidence.PAUSED,MediaEvidence.RESUMED,
            MediaEvidence.MENU,MediaEvidence.TRACK,MediaEvidence.MOVED,MediaEvidence.MATCHING_RESULTS->true
            else->false
        }
    }
}

/** One automatic reader across panel and background. Explicit Read stays available. */
internal class ReplySpeech {
    var serial=0L
        private set
    private var eligible=false
    private var claimed=false

    fun publish(episodePlaying:Boolean=false,cancelled:Boolean=false,mode:SpeechMode=SpeechMode.SMART,
                routine:Boolean=false,enabled:Boolean=true){
        serial++
        eligible=!cancelled&&mode.automatic(enabled,episodePlaying||routine)
        claimed=false
    }

    fun claim(id:Long):Boolean {
        if(id!=serial||!eligible||claimed)return false
        claimed=true
        return true
    }

    fun release(id:Long){
        if(id==serial)claimed=false
    }
}
