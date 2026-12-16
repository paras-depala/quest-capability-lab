package dev.quest.assistant

import org.junit.Assert.*
import org.junit.Test

class SubmissionPolicyTest {
    @Test fun mediaUsesOnlyTheGrantedSessionAndDoesNotRequireElevatedTools(){
        assertTrue(SubmissionPolicy.mediaPreauthorized(true,true,true,false))
        assertFalse(SubmissionPolicy.mediaPreauthorized(true,true,true,true))
        assertFalse(SubmissionPolicy.mediaPreauthorized(false,true,true,false))
        assertFalse(SubmissionPolicy.mediaPreauthorized(true,false,true,false))
        assertFalse(SubmissionPolicy.mediaPreauthorized(true,true,false,false))
        assertTrue(SubmissionPolicy.requiresDeviceApproval(false,true,false))
    }
    @Test fun noAuthorizationNoSubmission() {
        assertFalse(SubmissionPolicy.canSend("optional",false,true,true,false,"Hello"))
    }
    @Test fun paidCreditSettingsMustBeConfirmed() {
        assertFalse(SubmissionPolicy.canSend("optional",true,false,true,false,"Hello"))
    }
    @Test fun sessionAndModelRequired() {
        assertFalse(SubmissionPolicy.canSend(null,true,true,true,false,"Hello"))
        assertFalse(SubmissionPolicy.canSend("optional",true,true,false,false,"Hello"))
        assertFalse(SubmissionPolicy.canSend("unexpected",true,true,true,false,"Hello"))
    }
    @Test fun boundedExplicitRequestOnly() {
        assertFalse(SubmissionPolicy.canSend("always",true,true,true,true,"Hello"))
        assertFalse(SubmissionPolicy.canSend("always",true,true,true,false," "))
        assertFalse(SubmissionPolicy.canSend("always",true,true,true,false,"x".repeat(24001)))
        assertTrue(SubmissionPolicy.canSend("always",true,true,true,false,"Hello"))
    }
    @Test fun bothApprovalPoliciesFailClosed() {
        assertTrue(SubmissionPolicy.requiresApproval(null,false))
        assertTrue(SubmissionPolicy.requiresApproval("always",false))
        assertFalse(SubmissionPolicy.requiresApproval("optional",false))
        assertTrue(SubmissionPolicy.requiresApproval("optional",true))
    }
}
