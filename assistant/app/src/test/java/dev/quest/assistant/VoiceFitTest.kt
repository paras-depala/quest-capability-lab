package dev.quest.assistant

import org.junit.Assert.*
import org.junit.Test

class VoiceFitTest {
    @Test fun practiceChecksActualPhrasesWithoutRoutingThem(){
        val samples=VoiceFit.phrases.map{QuietTranscript(it+".",.9f,.1f)}
        for(i in 0 until 6){
            assertTrue(VoiceFit.matches(i,samples[i%3]))
            assertFalse(VoiceFit.matches(i,samples[(i+1)%3]))
            assertFalse(VoiceFit.matches(i,null))
        }
        assertFalse(VoiceFit.matches(1,samples[1].copy(confidence=.64f)))
        assertFalse(VoiceFit.matches(4,samples[1].copy(noSpeech=.56f)))
        assertFalse(VoiceFit.matches(1,samples[1].copy(text="I do not approve this action")))
        assertFalse(VoiceFit.matches(1,samples[1].copy(text="Approve")))
        assertEquals(UiSpeech("calibrate"),VoiceUiWords.natural("Calibrate my voice.",false))
        assertTrue(VoiceTurnRouter.route(samples[1],false,false,true) is VoiceTurn.Ignored)
    }
    @Test fun noProfileChangeWithoutCompleteComparisonAndBothCorrectDecisions(){
        assertNull(VoiceFit.choose(listOf(true,true,true)))
        assertNull(VoiceFit.choose(List(6){true}))
        assertNull(VoiceFit.choose(List(6){false}))
        assertNull(VoiceFit.choose(listOf(false,false,false,true,true,false)))
        assertNull(VoiceFit.choose(listOf(true,false,false,false,true,true)))
        assertEquals(true,VoiceFit.choose(listOf(true,false,true,true,true,true)))
        assertEquals(false,VoiceFit.choose(listOf(true,true,true,true,true,false)))
    }
}
