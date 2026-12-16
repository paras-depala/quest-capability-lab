package dev.quest.assistant

/** A session grant and a live recorder are different. Only the service can
 * report that it has actually opened the mic after a window focus change. */
internal object VoiceIndicator {
    const val PANEL_OWNER = "Voice controls are in the Assistant panel"
    const val OPENING = "Opening microphone"
    const val READY = "Microphone listening · no wake word · say Stop listening to end"

    fun line(active:Boolean, panel:String, meter:String, background:Boolean, service:String?):String {
        if (!active) return "Voice Mode: Off"
        if (!background) {
            if (panel == "Paused") return "Voice Mode: Panel paused · Permissions → Keep listening in other apps"
            return "Voice Mode: $panel$meter · Panel only"
        }
        if (!service.isNullOrBlank() && service != PANEL_OWNER) return "Background voice: $service"
        if (panel == "Paused") return "Voice Mode: Waiting for microphone handoff"
        return "Voice Mode: $panel$meter · Background voice enabled"
    }
}
