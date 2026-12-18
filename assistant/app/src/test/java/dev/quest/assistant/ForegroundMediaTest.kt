package dev.quest.assistant

import org.junit.Assert.assertEquals
import org.junit.Test

class ForegroundMediaTest {
    private val player = PlaybackTarget(MediaApp.STREMIO, "com.stremio.twod", 5)
    private val youtube = PlaybackTarget(MediaApp.YOUTUBE, MediaApp.YOUTUBE.packages.first(), 7)
    private val pause = QuietTranscript("Pause", .45f, .2f)
    private val resume = QuietTranscript("Resume", .55f, .2f)
    private val status = QuietTranscript("Status", .64f, .2f)

    private fun decide(value: QuietTranscript, armed: PlaybackTarget? = player,
                       current: PlaybackTarget? = armed, nearby: Boolean = true,
                       authorized: Boolean = true, echo: Boolean = false,
                       resuming: Boolean = false, paused: PlaybackTarget? = null,
                       stillPaused: Boolean = true, answer: PlayerCommand? = null,
                       players: ContinuousVoice.TurnPlayers = ContinuousVoice.TurnPlayers(armed)) =
        ForegroundMedia.decide(value, echo, nearby, players, current, authorized, resuming,
            paused, { stillPaused }, { answer }, { false })

    @Test fun weakPlayerCommandsHaveNoConversationFallback() {
        val local = ForegroundMedia.Local(MediaConversation.Control(PlaybackControl.PAUSE))
        for (score in listOf(.45f, .58f, .79f)) {
            val request = pause.copy(confidence = score)
            assertEquals(local, decide(request))
            assertEquals(ForegroundMedia.Ignore, decide(request, armed = null, nearby = false))
            assertEquals(ForegroundMedia.Ignore, decide(request, armed = youtube))
            assertEquals(ForegroundMedia.Ignore, decide(request, authorized = false))
            assertEquals(ForegroundMedia.Ignore, decide(request, current = player.copy(windowId = 8)))
            assertEquals(ForegroundMedia.Ignore, decide(request, answer = PlayerCommand(PlayerOp.SHOW)))
        }
        assertEquals(ForegroundMedia.Ignore, decide(pause.copy(confidence = .449f)))
        assertEquals(ForegroundMedia.Ignore, decide(pause.copy(noSpeech = .36f)))
        assertEquals(ForegroundMedia.Ignore, decide(pause.copy(confidence = .7f, noSpeech = .36f), nearby = false))
    }

    @Test fun trackRecoveryRequiresSamePlayerAndExactTypedCommand() {
        val command = requireNotNull(PlayerWords.parse("Subtitles"))
        val recovered = QuietTranscript("Subtitles", .93f, .08f, recoveredTrack = command)
        assertEquals(ForegroundMedia.Local(command), decide(recovered))
        assertEquals(ForegroundMedia.Ignore, decide(recovered, echo = true))
        assertEquals(ForegroundMedia.Ignore, decide(recovered, answer = command))
        assertEquals(ForegroundMedia.Ignore, decide(recovered.copy(text = "Open Stremio")))
        assertEquals(ForegroundMedia.Ignore, decide(recovered.copy(confidence = .64f)))
        assertEquals(ForegroundMedia.Ignore, decide(recovered, authorized = false))
        val players = ContinuousVoice.TurnPlayers(player)
        players.queue(3L, player.copy(windowId = 6))
        players.select(3L)
        assertEquals(ForegroundMedia.Ignore, decide(recovered, players = players))
        players.select(4L)
        assertEquals(ForegroundMedia.Ignore, decide(recovered, players = players))
    }

    @Test fun shortResumeOnlyUsesTheVerifiedPausedPlayer() {
        val local = ForegroundMedia.Local(MediaConversation.Control(PlaybackControl.RESUME))
        assertEquals(local, decide(resume, youtube, nearby = false, paused = youtube))
        assertEquals(ForegroundMedia.Ignore, decide(resume, youtube, nearby = false))
        assertEquals(ForegroundMedia.Ignore, decide(resume, youtube, nearby = false, paused = youtube, stillPaused = false))
        assertEquals(ForegroundMedia.Ignore, decide(resume, youtube, nearby = false, paused = youtube, current = player))
        assertEquals(ForegroundMedia.Ignore, decide(resume.copy(confidence = .54f), youtube, nearby = false, paused = youtube))
        assertEquals(local, decide(resume.copy(confidence = .45f), nearby = false, paused = player))
    }

    @Test fun resumeWindowAllowsOnlyPauseOrUniversalAbort() {
        val strong = pause.copy(confidence = .92f)
        assertEquals(ForegroundMedia.PauseAfterResume, decide(pause, resuming = true))
        assertEquals(ForegroundMedia.PauseAfterResume, decide(strong, youtube, resuming = true))
        assertEquals(ForegroundMedia.Ignore, decide(strong, current = youtube, resuming = true))
        assertEquals(ForegroundMedia.Ignore, decide(strong, resuming = true, authorized = false))
        assertEquals(ForegroundMedia.Ignore, decide(strong.copy(noSpeech = .36f), resuming = true))
        assertEquals(ForegroundMedia.Ignore, decide(status, resuming = true))
        assertEquals(ForegroundMedia.Ignore, decide(strong.copy(text = "Launch YouTube"), resuming = true))
        assertEquals(ForegroundMedia.Ordinary, decide(strong.copy(text = "Abort"), resuming = true, echo = true))
    }

    @Test fun ordinaryConversationAndStatusStaySeparateFromEcho() {
        assertEquals(ForegroundMedia.Status, decide(status))
        assertEquals(ForegroundMedia.Ignore, decide(status, echo = true))
        val chat = QuietTranscript("Tell me a short story", .72f, .1f)
        assertEquals(ForegroundMedia.Ordinary, decide(chat, nearby = false))
        assertEquals(ForegroundMedia.Ignore, decide(chat))
    }
}
