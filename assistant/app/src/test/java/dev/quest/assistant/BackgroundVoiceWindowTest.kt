package dev.quest.assistant

import dev.quest.assistant.BackgroundVoiceWindow.Command
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BackgroundVoiceWindowTest {
    private val session = BackgroundVoiceWindow(1_000L)

    private fun command(text: String, now: Long = 2_000L, score: Float = .95f, interruptOnly: Boolean = false) =
        session.accept(QuietTranscript(text, score, .15f), now, interruptOnly)

    @Test fun wakeIsExplicitAndSleepDisarmsLocalCommands() {
        assertNull(command("Switch to Work"))
        assertNull(command("Hey Assistant, switch to Work"))
        assertNull(command("Hey Assistant", score = .70f))
        assertEquals(Command.WAKE, command("Hey Assistant"))
        assertTrue(session.awake(2_001))
        assertEquals(Command.WORK, command("Switch to Work"))
        assertEquals(Command.STATUS, command("Battery level"))
        assertEquals(Command.SLEEP, command("Go to sleep"))
        assertNull(command("Status"))
    }

    @Test fun backgroundNeverApprovesLaunchesOrSubmitsPrompts() {
        assertEquals(Command.WAKE, command("Hey Assistant"))
        for (text in listOf("Approve", "Open YouTube", "Search Stremio for a film", "What is two plus two?")) {
            assertNull(command(text))
        }
        assertNull(command("Switch to Work", interruptOnly = true))
        assertNull(command("Hey Assistant", interruptOnly = true))
        assertEquals(Command.STOP, command("Stop everything", score = .45f, interruptOnly = true))
        assertFalse(session.awake(2_001))
        assertEquals(Command.OFF, command("Stop listening", interruptOnly = true))
    }

    @Test fun playbackRequestsRequireWakeAndAnIdleTurn() {
        assertNull(command("Pause"))
        assertEquals(Command.WAKE, command("Hey Assistant"))
        assertEquals(Command.PAUSE, command("Pause"))
        assertEquals(Command.RESUME, command("Resume playback"))
        assertNull(command("Pause", interruptOnly = true))
        assertNull(command("Resume", score = .60f))
    }

    @Test fun awakeWindowAndConsentHaveIndependentHardDeadlines() {
        assertEquals(Command.WAKE, command("Hey Assistant", now = 30_000))
        assertEquals(Command.STATUS, command("Status", now = 74_999))
        assertNull(command("Status", now = 119_999))
        assertEquals(Command.WAKE, command("Hey Assistant", now = 1_800_999))
        assertTrue(session.expired(1_801_000))
        assertNull(command("Status", now = 1_801_000))
        assertNull(command("Hey Assistant", now = 1_801_000))
        assertNull(command("Stop everything", now = 1_801_000))
    }
}
