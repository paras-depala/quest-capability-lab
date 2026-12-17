package dev.quest.assistant

/** Emits mute changes from 20 ms frames independently of the recognition endpoint. */
internal class SpeechMuteGate {
    private var held = false
    private var consecutive = 0

    fun accept(voiced: Boolean): Boolean? {
        if (voiced == held) {
            consecutive = 0
            return null
        }
        val required = if (voiced) 3 else 12
        consecutive++
        if (consecutive < required) return null
        consecutive = 0
        held = voiced
        return held
    }

    fun clear(): Boolean? {
        consecutive = 0
        if (!held) return null
        held = false
        return false
    }
}
