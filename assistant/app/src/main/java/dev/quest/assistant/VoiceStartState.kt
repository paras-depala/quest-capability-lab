package dev.quest.assistant

/** One pending Start across both surfaces. Tickets never retain an Activity. */
internal class VoiceStartState {
    enum class Step { WAIT, DISCARD, REQUEST, DENIED, START_LOCAL, START_BOTH, ADD_BACKGROUND }

    class Ticket(val epoch: Long, val listening: Boolean, val backgroundOnly: Boolean) {
        var requested = false
    }
    private var current: Ticket? = null

    fun begin(epoch: Long, listening: Boolean, backgroundOnly: Boolean = false) =
        Ticket(epoch, listening, backgroundOnly).also { current = it }

    // Stop cancels either surface's request. Destruction only retires the owner's ticket.
    fun cancel(ticket: Ticket? = current) {
        if (current === ticket) current = null
    }

    fun advance(ticket: Ticket, epoch: Long, enabled: Boolean, listening: Boolean, focused: Boolean,
                microphone: Boolean, background: Boolean, notifications: Boolean): Step {
        if (ticket !== current) return Step.DISCARD
        val step = when {
            ticket.epoch != epoch || !enabled || ticket.listening != listening -> Step.DISCARD
            ticket.backgroundOnly && (!listening || !background) -> Step.DISCARD
            !microphone && (ticket.requested || ticket.backgroundOnly) -> Step.DENIED
            !focused -> Step.WAIT
            !ticket.requested && (!microphone || background && !notifications) -> Step.REQUEST
            ticket.backgroundOnly -> Step.ADD_BACKGROUND
            background -> Step.START_BOTH
            else -> Step.START_LOCAL
        }
        // A notification denial cannot block local voice. The service still has
        // to pass the platform's own foreground start checks.
        if (step == Step.REQUEST) ticket.requested = true
        else if (step != Step.WAIT) current = null
        return step
    }
}
