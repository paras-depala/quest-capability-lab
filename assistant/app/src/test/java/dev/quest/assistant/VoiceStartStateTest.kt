package dev.quest.assistant

import dev.quest.assistant.VoiceStartState.Step
import org.junit.Assert.assertEquals
import org.junit.Test

class VoiceStartStateTest {
    private val starts = VoiceStartState()
    private val room = starts.begin(42L, listening = false)

    private fun next(ticket: VoiceStartState.Ticket = room, epoch: Long = 42L, enabled: Boolean = true,
                     listening: Boolean = false, focused: Boolean = true, microphone: Boolean = true,
                     background: Boolean = true, notifications: Boolean = true) =
        starts.advance(ticket, epoch, enabled, listening, focused, microphone, background, notifications)

    @Test fun grantedStartRunsOnceOnlyInTheInitiatingForeground() {
        assertEquals(Step.WAIT, next(focused = false))
        assertEquals(Step.START_BOTH, next())
        assertEquals(Step.DISCARD, next())
    }

    @Test fun permissionCallbackBeforeFocusWaitsAndNotificationDenialDoesNotLoop() {
        assertEquals(Step.REQUEST, next(microphone = false, notifications = false))
        assertEquals(Step.WAIT, next(focused = false, notifications = false))
        assertEquals(Step.START_BOTH, next(notifications = false))
    }

    @Test fun backgroundOptOutNeedsNoNotificationAndNeverStartsService() {
        assertEquals(Step.START_LOCAL, next(background = false, notifications = false))
        val panel = starts.begin(42L, listening = false)
        assertEquals(Step.REQUEST, next(panel, background = false, microphone = false))
        assertEquals(Step.START_LOCAL, next(panel, background = false))
    }

    @Test fun deniedMicConsumesStartEvenBeforeResume() {
        assertEquals(Step.REQUEST, next(microphone = false))
        assertEquals(Step.DENIED, next(microphone = false, focused = false))
        assertEquals(Step.DISCARD, next())
    }

    @Test fun stopOrAccessChangeRejectsDelayedGrants() {
        assertEquals(Step.REQUEST, next(microphone = false))
        starts.cancel()
        assertEquals(Step.DISCARD, next())
        val other = starts.begin(42L, listening = false)
        assertEquals(Step.REQUEST, next(other, notifications = false))
        assertEquals(Step.DISCARD, next(other, epoch = 43L))
        assertEquals(Step.DISCARD, next(starts.begin(42L, false), enabled = false))
    }

    @Test fun staleOwnerCannotStealOrCancelAnotherSurfacesActivation() {
        assertEquals(Step.REQUEST, next(microphone = false))
        val panel = starts.begin(42L, listening = false)
        starts.cancel(room)
        assertEquals(Step.DISCARD, next())
        assertEquals(Step.START_BOTH, next(panel))
        val later = starts.begin(42L, listening = false)
        starts.cancel(later)
        assertEquals(Step.DISCARD, next(later))
    }

    @Test fun backgroundOptInOnlyExtendsAnActiveSessionAndCannotReopenTheMic() {
        fun optIn() = starts.begin(42L, listening = true, backgroundOnly = true)
        assertEquals(Step.DISCARD, next(optIn(), listening = false))
        assertEquals(Step.DISCARD, next(optIn(), listening = true, background = false))
        assertEquals(Step.DENIED, next(optIn(), listening = true, microphone = false))
        val add = optIn()
        assertEquals(Step.WAIT, next(add, listening = true, focused = false))
        assertEquals(Step.REQUEST, next(add, listening = true, notifications = false))
        assertEquals(Step.ADD_BACKGROUND, next(add, listening = true, notifications = false))
        assertEquals(Step.DISCARD, next(add, listening = true))
    }
}
