package dev.quest.assistant
import org.junit.Assert.*
import org.junit.Test
class MasterPermissionTest {
    @Test fun explicitMasterCanPreauthorizeForceStop(){
        assertFalse(SubmissionPolicy.requiresDeviceApproval(false,false,true))
        assertFalse(SubmissionPolicy.requiresDeviceApproval(false,true,true))
        assertTrue(SubmissionPolicy.requiresDeviceApproval(false,true,false))
        assertTrue(SubmissionPolicy.requiresDeviceApproval(true,true,true))
        assertTrue(SubmissionPolicy.requiresDeviceApproval(true,false,true))
    }
}