package dev.quest.assistant

import org.junit.Assert.*
import org.junit.Test

class ApprovalWordsTest{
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
