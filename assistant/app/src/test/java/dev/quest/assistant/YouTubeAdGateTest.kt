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

    @Test fun selectionWithoutMicDoesNotArmPassiveWatchOrRepeatSkip(){
        val gate=YouTubeAdGate()
        assertTrue(gate.canAttempt(2,selection=true))
        assertFalse(gate.monitoring)
        assertFalse(gate.canAttempt(2))
        gate.attempt(2)
        assertFalse(gate.canAttempt(2,selection=true))
        assertFalse(gate.canAttempt(2,true,YouTubeAdGate.Part(2,2)))
        gate.content(2)
        gate.stop()
        assertFalse(gate.canAttempt(2,selection=true))
        gate.resume()
        assertTrue(gate.canAttempt(2,selection=true))
        assertFalse(gate.monitoring)
    }

    @Test fun consecutiveAdsNeedAnAdvancingCounterInTheSameBreak(){
        val gate=YouTubeAdGate()
        gate.session(1)
        val first=YouTubeAdGate.Part(1,2)
        val second=YouTubeAdGate.Part(2,2)
        gate.attempt(5,first)
        assertFalse(gate.canAttempt(5,true))
        assertFalse(gate.canAttempt(5,true,first))
        assertFalse(gate.canAttempt(5,true,YouTubeAdGate.Part(2,3)))
        assertTrue(gate.canAttempt(5,false,second))
        gate.attempt(5,second)
        assertFalse(gate.canAttempt(5,true,second))
        assertFalse(gate.canAttempt(5,true,first))
    }

    @Test fun disablingAutoSkipLeavesTheManualActionAndTheOneClickGuardIntact(){
        val gate=YouTubeAdGate()
        gate.session(3)
        assertFalse(gate.canMonitor(100,enabled=false))
        assertFalse(gate.canAttempt(8,selection=true,automatic=false))
        assertFalse(gate.canAttempt(8,automatic=false))
        assertTrue(gate.canAttempt(8,explicit=true,automatic=false))
        gate.attempt(8)
        assertFalse(gate.canAttempt(8,explicit=true,automatic=false))
        assertFalse(gate.canAttempt(8,automatic=true))
    }

    @Test fun discoveryCannotRenewAnExpiredWatchByRediscoveringTheSamePlayer(){
        val gate=YouTubeAdGate()
        gate.session(4)
        gate.watching(300L)
        gate.watching(900L)
        val end=300L+4*60*60_000L
        assertTrue(gate.canMonitor(end-1,true))
        assertFalse(gate.canMonitor(end,true))
        gate.session(4)
        assertFalse(gate.canMonitor(end,true))
        gate.resume()
        assertTrue(gate.canMonitor(end,true))
        gate.stop()
        assertFalse(gate.canMonitor(end,true))
        gate.session(5)
        assertTrue(gate.canMonitor(end,true))
    }

    @Test fun skipChecksStayFastDuringAdsButStopAfterSustainedSilence(){
        val cadence=YouTubeAdCadence()
        assertEquals(1800L,cadence.next(0,true,false){true})
        assertEquals(650L,cadence.next(1800,true,true){error("No audio query during ad")})
        assertEquals(1800L,cadence.next(2450,true,false){false})
        assertEquals(1800L,cadence.next(4250,true,false){false})
        assertEquals(1800L,cadence.next(6050,true,false){true})
        assertEquals(1800L,cadence.next(7850,true,false){false})
        assertNull(cadence.next(11450,true,false){false})
    }

    @Test fun transientUnknownPlayerGetsTheOriginalBoundedGracePeriod(){
        val cadence=YouTubeAdCadence()
        assertEquals(650L,cadence.next(0,false,false){true})
        assertEquals(1800L,cadence.next(11000,true,false){true})
        assertEquals(650L,cadence.next(14000,false,false){true})
        assertNull(cadence.next(26000,false,false){true})
    }
}
