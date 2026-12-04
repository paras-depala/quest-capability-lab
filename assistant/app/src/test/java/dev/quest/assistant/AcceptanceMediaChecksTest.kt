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
        val play = next(Check.YOUTUBE_PLAY)
        assertNull(checks.next(3))
        assertTrue(checks.summary().contains("YouTube search · Running"))
        assertTrue(checks.finish(play, MediaOutcome("Pause exposed.", MediaEvidence.PLAYER_CONTROL, youtube,
            searchObserved = true)))
        assertTrue(checks.summary().contains("YouTube search · Observed"))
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
        checks.finish(next(Check.YOUTUBE_PLAY), MediaOutcome("Launch accepted."))
        assertNull(next(Check.YOUTUBE_PAUSE).player)
        assertTrue(checks.summary().contains("YouTube search · Unverified"))
    }

    @Test fun failedPausePreventsResumeButStillAllowsTheCleanupProbe() {
        checks.start(3)
        checks.finish(next(Check.YOUTUBE_PLAY), MediaOutcome("Pause exposed.", MediaEvidence.PLAYER_CONTROL, youtube))
        checks.finish(next(Check.YOUTUBE_PAUSE), MediaOutcome("No unique Pause control."))
        val resume = next(Check.YOUTUBE_RESUME)
        assertNull(resume.player)
        checks.finish(resume, AcceptanceMediaChecks.Result(AcceptanceMediaChecks.Status.UNAVAILABLE))
        assertSame(youtube, next(Check.YOUTUBE_END_PAUSED).player)
    }

    @Test fun matchingSearchCanBeObservedEvenIfPlaybackIsNotVerified() {
        checks.start(3)
        val play = next(Check.YOUTUBE_PLAY)
        checks.finish(play, MediaOutcome("Android exposed no safe control for opening a result.", searchObserved = true))
        assertTrue(checks.summary().contains("YouTube search · Observed"))
        assertTrue(checks.summary().contains("YouTube playback · Unverified"))
        assertNull(next(Check.YOUTUBE_PAUSE).player)
    }

    @Test fun unavailableYouTubeFinishesBothRowsAndContinues() {
        checks.start(3)
        checks.finish(next(Check.YOUTUBE_PLAY), AcceptanceMediaChecks.Result(AcceptanceMediaChecks.Status.UNAVAILABLE))
        assertTrue(checks.summary().contains("YouTube search · Unavailable"))
        assertTrue(checks.summary().contains("YouTube playback · Unavailable"))
        assertNull(next(Check.YOUTUBE_PAUSE).player)
    }

    @Test fun permissionChangesAndStopDiscardQueuedWorkAndCallbacks() {
        checks.start(3)
        val oldSearch = next(Check.YOUTUBE_PLAY)
        assertNull(checks.next(4))
        assertFalse(checks.running())
        assertFalse(checks.finish(oldSearch, MediaOutcome("Late callback.", MediaEvidence.MATCHING_RESULTS)))
        assertTrue(checks.start(3))
        val newSearch = next(Check.YOUTUBE_PLAY)
        assertFalse(checks.finish(oldSearch, MediaOutcome("Stale callback.", MediaEvidence.MATCHING_RESULTS)))
        checks.cancel()
        assertFalse(checks.finish(newSearch, MediaOutcome("Late callback.", MediaEvidence.MATCHING_RESULTS)))
        assertNull(checks.next(3))
    }

    private fun next(expected: Check): AcceptanceMediaChecks.Probe =
        requireNotNull(checks.next(3)).also { assertEquals(expected, it.check) }
}
