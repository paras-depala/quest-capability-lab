package dev.quest.assistant

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackApprovalTest {
    private val youtube = PlaybackTarget(MediaApp.YOUTUBE, "com.google.android.youtube.vr", 8)
    private val approval = PlaybackApproval(PlaybackControl.PAUSE, youtube, 5L, 12L, 1_000L)

    @Test fun approvalArmsAfterThePromptAndCannotExtendItsDeadline() {
        assertFalse(approval.ready(2_000L))
        approval.promptSpoken(2_000L)
        assertFalse(approval.ready(2_649L))
        assertTrue(approval.ready(2_650L))
        approval.waitForPrompt()
        assertFalse(approval.ready(3_000L))
        approval.promptSpoken(25_500L)
        assertFalse(approval.ready(26_150L))
        assertFalse(approval.valid(26_000L, youtube, 5L, 12L))
    }

    @Test fun approvalIsBoundToTheSamePackageWindowAndPermissionContext() {
        assertTrue(approval.valid(2_000L, youtube, 5L, 12L))
        assertFalse(approval.valid(2_000L, null, 5L, 12L))
        assertFalse(approval.valid(2_000L, youtube.copy(windowId = 9), 5L, 12L))
        assertFalse(approval.valid(2_000L, youtube.copy(packageName = "com.google.android.youtube"), 5L, 12L))
        assertFalse(approval.valid(2_000L, youtube, 6L, 12L))
        assertFalse(approval.valid(2_000L, youtube, 5L, 13L))
    }
}
