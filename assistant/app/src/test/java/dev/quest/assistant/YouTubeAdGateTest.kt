package dev.quest.assistant

import org.junit.Assert.*
import org.junit.Test

class YouTubeAdGateTest {
    @Test fun oneAttemptAcrossAutomaticAndSpokenCommands(){
        val gate=YouTubeAdGate()
        assertFalse(gate.canAttempt(7))
        assertTrue(gate.canAttempt(7,true))
        gate.session(1)
        assertTrue(gate.canAttempt(7))
        gate.attempt(7)
        gate.session(1)
        assertFalse(gate.canAttempt(7))
        assertFalse(gate.canAttempt(7,true))
        gate.content(8)
        assertFalse(gate.canAttempt(7))
        gate.content(7)
        assertTrue(gate.canAttempt(7))
    }
    @Test fun stopAndSessionLimitsSurviveThePollingLoop(){
        val gate=YouTubeAdGate()
        gate.session(1)
        gate.stop()
        gate.session(1)
        assertFalse(gate.monitoring)
        gate.resume()
        repeat(24){
            assertTrue(gate.canAttempt(42))
            gate.attempt(42)
            gate.content(42)
        }
        assertFalse(gate.monitoring)
        gate.resume()
        assertFalse(gate.monitoring)
        gate.session(2)
        assertTrue(gate.monitoring)
        assertFalse(gate.canAttempt(-1))
        gate.session(0)
        assertFalse(gate.monitoring)
    }
}
