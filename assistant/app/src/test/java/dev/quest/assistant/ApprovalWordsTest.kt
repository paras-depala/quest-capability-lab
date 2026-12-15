package dev.quest.assistant

import org.junit.Assert.*
import org.junit.Test

class ApprovalWordsTest{
    @Test fun fullDecisionStillNeedsClearSpeechAndAnActiveApproval(){
        val full="I approve this action."
        val confident=QuietTranscript(full,.89f,.05f)
        assertEquals(VoiceDecision.APPROVE,ApprovalWords.local(confident))
        assertTrue(VoiceTurnRouter.route(confident,false,false,true) is VoiceTurn.Ignored)
        assertNull(ApprovalWords.local(confident.copy(confidence=.64f)))
        assertNull(ApprovalWords.local(confident.copy(noSpeech=.56f)))
        assertEquals("Recognition uncertain.",ApprovalWords.rejection(confident.copy(confidence=.64f)))
        assertEquals("Too little speech detected.",ApprovalWords.rejection(confident.copy(noSpeech=.56f)))
        for(phrase in listOf("Do not approve this action","Should I approve this action?",
            "I approve this action or say deny","I approve this action and another","approved","I don't approve")){
            val other=confident.copy(text=phrase)
            assertNull(ApprovalWords.local(other))
            assertEquals("Decision words did not match.",ApprovalWords.rejection(other))
        }
    }

    @Test fun explicitWordsOnly(){
        assertEquals(VoiceDecision.APPROVE,ApprovalWords.parse(listOf("Approve."),floatArrayOf(.95f)))
        assertEquals(VoiceDecision.DENY,ApprovalWords.parse(listOf("deny"),null))
        assertEquals(VoiceDecision.STOP,ApprovalWords.parse(listOf("stop"),null))
        assertEquals(VoiceDecision.CANCEL,ApprovalWords.parse(listOf("cancel"),null))
        assertEquals(VoiceDecision.REPEAT,ApprovalWords.parse(listOf("repeat"),null))
        for(text in listOf("do not approve","I might approve","yes","approved","approve or deny","")){
            assertNull(ApprovalWords.parse(listOf(text),null))
        }
        assertNull(ApprovalWords.parse(listOf("approve","deny"),floatArrayOf(.99f,.2f)))
        assertNull(ApprovalWords.parse(listOf("approve"),floatArrayOf(.4f)))
        assertNull(ApprovalWords.parse(emptyList(),null))
    }
}
