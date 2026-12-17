package dev.quest.assistant

import org.junit.Assert.*
import org.junit.Test

class MicrophoneGuardTest {
    @Test fun androidSilencingAndHeadsetMuteIndependentlyPreventReadiness() {
        for ((issue, expected) in listOf(
            MicrophoneIssue.detect(false, true, true) to MicrophoneIssue.PERMISSION,
            MicrophoneIssue.detect(true, true, false) to MicrophoneIssue.MUTED,
            MicrophoneIssue.detect(true, false, true) to MicrophoneIssue.SILENCED
        )) {
            val failures = mutableListOf<String>()
            val capture = MicrophoneGuard({ issue }) { failures.add(it) }
            assertFalse(capture.available())
            assertEquals(listOf(expected.message), failures)
            assertEquals(expected != MicrophoneIssue.PERMISSION, MicrophoneIssue.retryable(failures.single()))
        }
        assertFalse(MicrophoneIssue.retryable("Model unavailable"))
    }

    @Test fun revocationOrMuteDiscardsQueuedDecodesEvenAfterAccessReturns() {
        for (restriction in MicrophoneIssue.entries) {
            val failures = mutableListOf<String>()
            var issue: MicrophoneIssue? = null
            fun recorder() = MicrophoneGuard({ issue }) { failures.add(it) }
            val old = recorder()
            assertTrue(old.available())
            assertTrue(old.fresh(100L, 500L))
            issue = restriction
            assertFalse(old.available())
            issue = null
            old.fail("Concurrent read failure")
            assertTrue(old.mayReportFailure())
            assertFalse(old.available())
            assertFalse(old.fresh(100L, 650L))
            assertEquals(listOf(restriction.message), failures)
            old.stop()
            assertFalse(old.mayReportFailure())
            assertTrue(recorder().available())
        }
    }

    @Test fun quietInputWaitsAndTheDeliveryDeadlineIncludesQueueTime() {
        val capture = MicrophoneGuard({ MicrophoneIssue.detect(true, false, false) }) { fail(it) }
        val endpoint = QuietEndpoint.forTurn(false, false, false)
        repeat(500) {
            assertTrue(capture.available())
            assertEquals(QuietEndpoint.Event.WAIT, endpoint.accept(false))
        }
        assertTrue(capture.fresh(10_000L, 25_000L))
        assertFalse(capture.fresh(10_000L, 25_001L))
        assertFalse(capture.fresh(10_000L, 9_999L))
        capture.stop()
        capture.fail("Reader stopped after handoff")
        assertFalse(capture.fresh(10_000L, 10_001L))
        assertFalse(capture.available())
    }
}
