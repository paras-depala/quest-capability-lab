package dev.quest.assistant

import dev.quest.assistant.AcceptanceMediaChecks.Check
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class AcceptanceMediaChecksTest {
    private val checks = AcceptanceMediaChecks()
    private val youtube = PlaybackTarget(MediaApp.YOUTUBE, "com.google.android.youtube.vr", 8)

    @Test fun sweepUsesTheVerifiedPlayerAndLeavesItPaused() {
        assertTrue(checks.start(3))
        assertFalse(checks.start(3))
        val search = next(Check.YOUTUBE_SEARCH)
        assertNull(checks.next(3))
        assertTrue(checks.finish(search, MediaOutcome("Matching results.", MediaEvidence.MATCHING_RESULTS)))
        val play = next(Check.YOUTUBE_PLAY)
        assertTrue(checks.finish(play, MediaOutcome("Pause exposed.", MediaEvidence.PLAYER_CONTROL, youtube)))
        val pause = next(Check.YOUTUBE_PAUSE)
        assertSame(youtube, pause.player)
        checks.finish(pause, MediaOutcome("Play exposed.", MediaEvidence.PAUSED))
        val resume = next(Check.YOUTUBE_RESUME)
        assertSame(youtube, resume.player)
        checks.finish(resume, MediaOutcome("Pause exposed.", MediaEvidence.RESUMED))
        assertSame(youtube, next(Check.YOUTUBE_END_PAUSED).player)
    }

    @Test fun launchAcceptanceAloneCannotEnablePlayerControlsOrPassSearch() {
        checks.start(3)
        checks.finish(next(Check.YOUTUBE_SEARCH), MediaOutcome("Launch accepted."))
        checks.finish(next(Check.YOUTUBE_PLAY), MediaOutcome("Launch accepted."))
        assertNull(next(Check.YOUTUBE_PAUSE).player)
        assertTrue(checks.summary().contains("YouTube search · Unverified"))
    }

    @Test fun failedPausePreventsResumeButStillAllowsTheCleanupProbe() {
        checks.start(3)
        checks.finish(next(Check.YOUTUBE_SEARCH), MediaOutcome("Matching results.", MediaEvidence.MATCHING_RESULTS))
        checks.finish(next(Check.YOUTUBE_PLAY), MediaOutcome("Pause exposed.", MediaEvidence.PLAYER_CONTROL, youtube))
        checks.finish(next(Check.YOUTUBE_PAUSE), MediaOutcome("No unique Pause control."))
        val resume = next(Check.YOUTUBE_RESUME)
        assertNull(resume.player)
        checks.finish(resume, AcceptanceMediaChecks.Result(AcceptanceMediaChecks.Status.UNAVAILABLE))
        assertSame(youtube, next(Check.YOUTUBE_END_PAUSED).player)
    }

    @Test fun permissionChangesAndStopDiscardQueuedWorkAndCallbacks() {
        checks.start(3)
        val oldSearch = next(Check.YOUTUBE_SEARCH)
        assertNull(checks.next(4))
        assertFalse(checks.running())
        assertFalse(checks.finish(oldSearch, MediaOutcome("Late callback.", MediaEvidence.MATCHING_RESULTS)))
        assertTrue(checks.start(3))
        val newSearch = next(Check.YOUTUBE_SEARCH)
        assertFalse(checks.finish(oldSearch, MediaOutcome("Stale callback.", MediaEvidence.MATCHING_RESULTS)))
        checks.cancel()
        assertFalse(checks.finish(newSearch, MediaOutcome("Late callback.", MediaEvidence.MATCHING_RESULTS)))
        assertNull(checks.next(3))
    }

    private fun next(expected: Check): AcceptanceMediaChecks.Probe =
        requireNotNull(checks.next(3)).also { assertEquals(expected, it.check) }
}
