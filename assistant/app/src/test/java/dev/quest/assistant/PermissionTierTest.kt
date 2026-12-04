package dev.quest.assistant
import org.junit.Assert.*
import org.junit.Test
class PermissionTierTest {
    @Test fun submissionAndEffectsHaveIndependentApprovalGates(){
        assertFalse(SubmissionPolicy.requiresApproval("optional",false))
        assertTrue(SubmissionPolicy.requiresNativeApproval(true,false))
        assertTrue(SubmissionPolicy.requiresApproval("always",false))
        assertFalse(SubmissionPolicy.requiresNativeApproval(false,false))
        assertTrue(SubmissionPolicy.requiresNativeApproval(false,true))
        assertTrue(SubmissionPolicy.requiresApproval("optional",true))
    }
}
