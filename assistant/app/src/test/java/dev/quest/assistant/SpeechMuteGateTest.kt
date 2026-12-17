package dev.quest.assistant

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SpeechMuteGateTest {
    private val gate = SpeechMuteGate()

    private fun start() {
        repeat(2) { assertNull(gate.accept(true)) }
        assertEquals(true, gate.accept(true))
    }

    private fun release() {
        repeat(11) { assertNull(gate.accept(false)) }
        assertEquals(false, gate.accept(false))
    }

    @Test fun briefSoundsDoNotAccumulateAcrossSilence() {
        repeat(20) {
            repeat(2) { assertNull(gate.accept(true)) }
            assertNull(gate.accept(false))
        }
        start()
    }

    @Test fun jitterDoesNotReleaseOrMuteTwice() {
        start()
        repeat(200) { assertNull(gate.accept(true)) }
        repeat(3) {
            repeat(11) { assertNull(gate.accept(false)) }
            assertNull(gate.accept(true))
        }
        release()
        repeat(100) { assertNull(gate.accept(false)) }
    }

    @Test fun speechCanRearmWithinOneRecognitionTurn() {
        start()
        release()
        start()
        release()
    }

    @Test fun clearingDiscardsPendingFramesAndReleasesOnlyOnce() {
        assertNull(gate.clear())
        repeat(2) { assertNull(gate.accept(true)) }
        assertNull(gate.clear())
        start()
        repeat(11) { assertNull(gate.accept(false)) }
        assertEquals(false, gate.clear())
        assertNull(gate.clear())
        start()
        release()
        assertNull(gate.clear())
    }
}
