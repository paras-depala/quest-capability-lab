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
        assertEquals(40,QuietEndpoint.forTurn(false,false,false).silenceFrames)
        assertEquals(45,QuietEndpoint.forTurn(false,false,true).silenceFrames)
        assertEquals(25,QuietEndpoint.forTurn(true,false,true).silenceFrames)
        val continuous=QuietEndpoint.forTurn(false,false,true)
        repeat(QuietEndpoint.MAX_FRAMES-1){continuous.accept(true)}
        assertEquals(QuietEndpoint.Event.DROP,continuous.accept(true))
    }
    @Test fun earlyDecodeIsNotAnEarlySubmission(){
        fun turn()=QuietEndpoint.forTurn(false,false,false)
        val e=turn()
        repeat(80){e.accept(true)}
        repeat(15){assertEquals(QuietEndpoint.Event.CONTINUE,e.accept(false))}
        assertTrue(e.previewDue)
        repeat(24){assertEquals(QuietEndpoint.Event.CONTINUE,e.accept(false))}
        assertEquals(QuietEndpoint.Event.COMPLETE,e.accept(false))
        assertEquals(40,e.completedSilence)
        repeat(50){e.accept(true)}
        repeat(17){e.accept(false)}
        e.accept(true)
        assertFalse(e.previewDue)
        repeat(69){assertEquals(QuietEndpoint.Event.CONTINUE,e.accept(false))}
        assertEquals(QuietEndpoint.Event.COMPLETE,e.accept(false))
        assertEquals(70,e.completedSilence)
        repeat(510){e.accept(true)}
        repeat(99){assertEquals(QuietEndpoint.Event.CONTINUE,e.accept(false));assertFalse(e.previewDue)}
        assertEquals(QuietEndpoint.Event.COMPLETE,e.accept(false))
    }
    @Test fun windowIncludesFullUtteranceAndPadding(){
        for(samples in 32000..160000 step 319){
            val frames=QuietDecoder.context(samples)
            assertTrue(frames*320>=samples+32000)
            assertEquals(0,frames%64)
        }
        assertEquals(320,QuietDecoder.context(32000))
        assertEquals(0,QuietDecoder.context(160001))
        assertEquals(0,QuietDecoder.context(31999))
        assertNull(QuietDecoder.decode(ShortArray(32000),false,false,true,{true}))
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
