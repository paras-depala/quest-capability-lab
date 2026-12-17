package dev.quest.assistant

import org.junit.Assert.*
import org.junit.Test

class RosieAccessTest {
    private fun ordinaryActions(access: RosieAccess) {
        assertFalse(SubmissionPolicy.requiresApproval(access.approval, false))
        assertTrue(SubmissionPolicy.requiresApproval(access.approval, true))
        assertTrue(SubmissionPolicy.mediaPreauthorized(
            true, access.nativeTools, access.appTools, access.confirmNative
        ))
    }

    private fun noSensitiveAccess(access: RosieAccess) {
        assertFalse(access.voice)
        assertFalse(access.room)
        assertFalse(access.shellTools)
        assertFalse(access.allowAllActions)
        assertTrue(SubmissionPolicy.requiresDeviceApproval(access.confirmNative, true, access.allowAllActions))
    }

    @Test fun firstEntryAndEndUseTheSameSilentDefaults() {
        val entry = requireNotNull(RosieAccess.panelDefaults(null, busy = false))
        assertSame(RosieAccess.typed, entry)
        ordinaryActions(entry)
        noSensitiveAccess(entry)
    }

    @Test fun resumeNeverReplacesActiveOrRestrictedSessions() {
        for (existing in listOf("optional", "always", "unknown")) {
            assertNull(RosieAccess.panelDefaults(existing, busy = false))
        }
        assertNull(RosieAccess.panelDefaults(null, busy = true))
        assertSame(RosieAccess.Start.BUSY, RosieAccess.start(busy = true, customAccess = false))
        assertSame(RosieAccess.Start.BUSY, RosieAccess.start(busy = true, customAccess = true))
    }

    @Test fun startingWithCustomAccessOnlyResumesPanelVoice() {
        assertSame(RosieAccess.Start.RESUME_CUSTOM, RosieAccess.start(busy = false, customAccess = true))
    }

    @Test fun explicitStartEnablesTheSessionWithoutChangingTheNextEntry() {
        assertSame(RosieAccess.Start.NEW_SESSION, RosieAccess.start(busy = false, customAccess = false))
        val started = RosieAccess.started
        ordinaryActions(started)
        assertTrue(started.voice)
        assertTrue(started.room)
        assertTrue(started.shellTools)
        assertTrue(started.allowAllActions)
        assertFalse(SubmissionPolicy.requiresDeviceApproval(started.confirmNative, true, started.allowAllActions))
        noSensitiveAccess(requireNotNull(RosieAccess.panelDefaults(null, busy = false)))
    }

    @Test fun accountChangeRevokesHandsFreeAndDoesNotGrantPreviouslyDisabledTools() {
        val revoked = RosieAccess.accountChange(confirmRequests = false, nativeTools = true, appTools = true)
        noSensitiveAccess(revoked)
        assertTrue(revoked.confirmNative)
        assertNull(RosieAccess.panelDefaults(revoked.approval, busy = false))
        val manual = RosieAccess.accountChange(confirmRequests = true, nativeTools = false, appTools = true)
        assertFalse(manual.nativeTools)
        assertFalse(manual.appTools)
        assertTrue(SubmissionPolicy.requiresApproval(manual.approval, false))
        assertNull(RosieAccess.panelDefaults(manual.approval, busy = false))
    }

    @Test fun neitherModeBypassesAccountUsageOrModelRequirements() {
        for (access in listOf(RosieAccess.typed, RosieAccess.started)) {
            assertFalse(SubmissionPolicy.canSend(access.approval, false, true, true, false, "Hello"))
            assertFalse(SubmissionPolicy.canSend(access.approval, true, false, true, false, "Hello"))
            assertFalse(SubmissionPolicy.canSend(access.approval, true, true, false, false, "Hello"))
        }
    }
}
