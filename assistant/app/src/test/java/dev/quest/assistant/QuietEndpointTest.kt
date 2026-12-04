package dev.quest.assistant

import org.junit.Assert.*
import org.junit.Test

class QuietEndpointTest {
    @Test fun silenceNeverStartsAnUtterance(){
        val e=QuietEndpoint()
        repeat(5000){assertEquals(QuietEndpoint.Event.WAIT,e.accept(false))}
        assertFalse(e.active)
    }
    @Test fun twoSecondsOfTrailingSilence(){
        val e=QuietEndpoint()
        repeat(2){assertEquals(QuietEndpoint.Event.WAIT,e.accept(true))}
        assertEquals(QuietEndpoint.Event.START,e.accept(true))
        repeat(20){assertEquals(QuietEndpoint.Event.CONTINUE,e.accept(true))}
        repeat(99){assertEquals(QuietEndpoint.Event.CONTINUE,e.accept(false))}
        assertEquals(QuietEndpoint.Event.COMPLETE,e.accept(false))
        assertFalse(e.active)
    }
    @Test fun shortPauseDoesNotSubmit(){
        val e=QuietEndpoint()
        repeat(20){e.accept(true)}
        repeat(50){assertEquals(QuietEndpoint.Event.CONTINUE,e.accept(false))}
        repeat(20){assertEquals(QuietEndpoint.Event.CONTINUE,e.accept(true))}
        repeat(99){assertEquals(QuietEndpoint.Event.CONTINUE,e.accept(false))}
        assertEquals(QuietEndpoint.Event.COMPLETE,e.accept(false))
    }
    @Test fun impulseAndOverlongAudioAreDropped(){
        val e=QuietEndpoint();repeat(3){e.accept(true)};repeat(99){e.accept(false)}
        assertEquals(QuietEndpoint.Event.DROP,e.accept(false))
        repeat(QuietEndpoint.MAX_FRAMES-1){e.accept(true)}
        assertEquals(QuietEndpoint.Event.DROP,e.accept(true))
        assertFalse(e.active)
    }
}
