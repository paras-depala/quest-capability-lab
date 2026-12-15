package dev.quest.assistant

import org.junit.Assert.*
import org.junit.Test

class QuietEndpointTest {
    @Test fun backgroundAcceptsShortWordsWithoutCuttingOffDictationOrAllowingImpulses(){
        fun complete(frames:Int,background:Boolean):QuietEndpoint.Event{
            val e=QuietEndpoint.forTurn(false,false,background)
            repeat(frames){e.accept(true)}
            repeat(e.silenceFrames-1){e.accept(false)}
            return e.accept(false)
        }
        assertEquals(QuietEndpoint.Event.COMPLETE,complete(8,true))
        assertEquals(QuietEndpoint.Event.DROP,complete(3,true))
        assertEquals(QuietEndpoint.Event.DROP,complete(8,false))
        assertEquals(100,QuietEndpoint.forTurn(false,false,false).silenceFrames)
        assertEquals(45,QuietEndpoint.forTurn(false,false,true).silenceFrames)
        assertEquals(25,QuietEndpoint.forTurn(true,false,true).silenceFrames)
        val continuous=QuietEndpoint.forTurn(false,false,true)
        repeat(QuietEndpoint.MAX_FRAMES-1){continuous.accept(true)}
        assertEquals(QuietEndpoint.Event.DROP,continuous.accept(true))
    }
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
