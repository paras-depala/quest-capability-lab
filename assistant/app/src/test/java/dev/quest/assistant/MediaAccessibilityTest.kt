package dev.quest.assistant

import org.junit.Assert.assertEquals
import org.junit.Test

class MediaAccessibilityTest {
    @Test fun onlyAConnectedServiceCanBeReportedReady() {
        assertEquals(MediaAccessState.CONNECTED, MediaAccessState.from(true, null, null))
        assertEquals(MediaAccessState.ENABLED, MediaAccessState.from(false, true, true))
        assertEquals(MediaAccessState.OFF, MediaAccessState.from(false, false, true))
        assertEquals(MediaAccessState.NOT_LISTED, MediaAccessState.from(false, false, false))
        assertEquals(MediaAccessState.UNKNOWN, MediaAccessState.from(false, null, true))
    }

    @Test fun deferredRunNeedsTheSamePermissionContextAndAConnectedService() {
        val request = MediaSetupWait(deadline = 100, epoch = 4, operation = 9)
        assertEquals(MediaSetupWait.Decision.WAIT, request.decision(50, 4, 9, connected = false))
        assertEquals(MediaSetupWait.Decision.RUN, request.decision(50, 4, 9, connected = true))
        assertEquals(MediaSetupWait.Decision.INVALID, request.decision(50, 5, 9, connected = true))
        assertEquals(MediaSetupWait.Decision.INVALID, request.decision(50, 4, 10, connected = true))
        assertEquals(MediaSetupWait.Decision.INVALID, request.decision(100, 4, 9, connected = true))
    }
}
