package dev.quest.assistant

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TypedPlayerSendTest {
    @Test fun playerCommandsIncludeChoicesThatNeedFocusBeforeRouting() {
        for (text in listOf(
            "Close Stremio", "Close the sidebar", "Skip the ad",
            "On YouTube Home, play the first video", "Scroll down", "Play the second one",
            "Pause", "Resume"
        )) assertTrue(text, TypedPlayerSend.needsWindow(text))
    }

    @Test fun chatAndOtherLocalRequestsDoNotWaitForTheKeyboard() {
        for (text in listOf("", "Explain how YouTube works", "Open history", "Battery level"))
            assertFalse(text, TypedPlayerSend.needsWindow(text))
    }

    @Test fun pendingSendRequiresTheOriginalContextAndExactDraft() {
        val ticket = TypedPlayerSend.Ticket("room:1", "Scroll down", 1000L)
        assertTrue(ticket.valid("room:1", "Scroll down", 1100L))
        assertFalse(ticket.valid("room:2", "Scroll down", 1100L))
        assertFalse(ticket.valid("room:1", "Scroll up", 1100L))
        assertFalse(ticket.valid("room:1", "Scroll down ", 1100L))
    }

    @Test fun onePendingSendCannotDuplicateOrConsumeItsReplacement() {
        val gate = TypedPlayerSend()
        val first = TypedPlayerSend.Ticket("panel", "Pause", 5000L)
        val second = TypedPlayerSend.Ticket("panel", "Pause", 5001L)
        assertTrue(gate.begin(first))
        assertFalse(gate.begin(second))
        gate.cancel()
        assertTrue(gate.begin(second))
        assertFalse(gate.take(first))
        assertTrue(gate.take(second))
        assertFalse(gate.take(second))
    }

    @Test fun ticketAcceptsOnlyTheInclusiveDismissalInterval() {
        val ticket = TypedPlayerSend.Ticket("panel", "Pause", 5000L)
        assertFalse(ticket.valid("panel", "Pause", 4999L))
        assertTrue(ticket.valid("panel", "Pause", 5000L))
        assertTrue(ticket.valid("panel", "Pause", 6200L))
        assertFalse(ticket.valid("panel", "Pause", 6201L))
    }
}
