package dev.quest.assistant

import org.junit.Assert.*
import org.junit.Test
class VoiceInterruptTest {
    private fun heard(text:String,score:Float=.55f,noSpeech:Float=.2f)=QuietTranscript(text,score,noSpeech)
    @Test fun abortWordsWorkEvenWhenControlScoreIsTooLow(){
        for(text in listOf("Abort","Stop.","Cancel","Assistant abort","Stop talking","Please stop","Stop everything")){
            assertEquals(VoiceTurn.Control(UiSpeech("stop")),VoiceTurnRouter.route(heard(text),false,true,true))
            assertEquals(VoiceTurn.Control(UiSpeech("stop")),VoiceTurnRouter.route(heard(text),false,false,true,true))
        }
        assertTrue(VoiceTurnRouter.route(heard("Abort",.1f),false,false,true) is VoiceTurn.Ignored)
        assertNull(AbortWords.command("tell me how to stop an app"))
    }
    @Test fun interruptModeCannotSubmitOrApprove(){
        for(text in listOf("Approve","Open YouTube","Assistant click Save","What is the time?")){
            assertTrue(VoiceTurnRouter.route(heard(text,.99f),false,false,true,true) is VoiceTurn.Ignored)
        }
    }
    @Test fun localApprovalOnlyExplicitWords(){
        assertEquals(VoiceDecision.APPROVE,ApprovalWords.local(heard("Approve.",.70f)))
        assertEquals(VoiceDecision.APPROVE,ApprovalWords.local(heard("I approve",.70f)))
        assertEquals(VoiceDecision.STOP,ApprovalWords.local(heard("Abort",.40f)))
        assertEquals(VoiceDecision.STOP,ApprovalWords.local(heard("Stop everything",.40f)))
        assertNull(ApprovalWords.local(heard("Approve",.40f)))
        assertNull(ApprovalWords.local(heard("Approve",.9f,.9f)))
        for(text in listOf("yes","do not approve","approved","a proof","approve or deny")){
            assertNull(ApprovalWords.local(heard(text,.99f)))
        }
    }
    @Test fun stopOnlyWindowsAreShortAndBounded(){
        val endpoint=QuietEndpoint(25,5,120,true)
        repeat(10){endpoint.accept(true)}
        repeat(24){assertEquals(QuietEndpoint.Event.CONTINUE,endpoint.accept(false))}
        assertEquals(QuietEndpoint.Event.COMPLETE,endpoint.accept(false))
        val window=QuietEndpoint(25,5,120,true)
        repeat(119){window.accept(true)}
        assertEquals(QuietEndpoint.Event.COMPLETE,window.accept(true))
        val approval=QuietEndpoint(45,5,120,false)
        repeat(119){approval.accept(true)}
        assertEquals(QuietEndpoint.Event.DROP,approval.accept(true))
    }
}
