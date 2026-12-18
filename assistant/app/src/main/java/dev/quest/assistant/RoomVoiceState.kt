package dev.quest.assistant

/** Main thread. A new XR interval starts at the current reply, never at history. */
internal class RoomVoiceState {
    enum class Owner { NONE, ROOM }
    var owner = Owner.NONE
        private set
    private var seen = 0L
    private var scope: String? = null
    var generation = 0L
        private set

    fun update(focused: Boolean, panelInFront: Boolean, context: String, serial: Long) {
        // Background access does not select the recorder. Only focus does.
        val next = if (focused && !panelInFront) Owner.ROOM else Owner.NONE
        if (next != owner || scope != context) {
            generation++
            seen = serial
            scope = context
            owner = next
        }
    }

    fun claim(serial: Long, enabled: Boolean, claim: (Long) -> Boolean): Boolean {
        if (serial == seen) return false
        seen = serial
        return owner == Owner.ROOM && enabled && claim(serial)
    }

    fun localMic(started: Boolean, allowed: Boolean) = owner == Owner.ROOM && started && allowed
}

/** Only a successful typed turn may clear the matching text. Speech uses a separate path. */
internal class RoomDraft {
    private var sent: String? = null
    private var serial = 0L
    val pending get() = sent != null
    fun typed(text: String, before: Long) { sent = text; serial = before }
    fun reset() { sent = null }
    fun completed(current: String, after: Long): Boolean {
        val clear = sent == current && serial != after
        reset()
        return clear
    }
}

internal object ForegroundTurns {
    // A weak local command must never fall through to conversational tools.
    fun player(value: QuietTranscript?, armed: PlaybackTarget?, current: PlaybackTarget?,
               answer: (String) -> PlayerCommand?): MediaConversation.Step? {
        val step = ContinuousVoice.localPlayer(value) ?: return null
        val text = ContinuousVoice.clean(requireNotNull(value).text)
        return step.takeIf { ContinuousVoice.localScope(armed, current, answer(text)) }
    }
}
