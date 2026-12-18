package dev.quest.assistant

import org.junit.Assert.*
import org.junit.Test

class PlayerWindowRequestTest {
    private val youtube = PlaybackTarget(MediaApp.YOUTUBE, "com.google.android.apps.youtube.vr.oculus", 18)
    private val closeYouTube = PlayerAppClose(MediaApp.YOUTUBE)
    private val closeStremio = PlayerAppClose(MediaApp.STREMIO)
    private val examples = mapOf(
        "close YouTube" to closeYouTube, "Close the YouTube app." to closeYouTube,
        "Hey Rosie, can you please close YouTube VR for me?" to closeYouTube,
        "exit the You Tube window" to closeYouTube, "Quit the YouTube VR app" to closeYouTube,
        "Close Stremio" to closeStremio, "Close Streamio two D." to closeStremio,
        "Close the Stremio 2D app" to closeStremio, "close Stremio 2-D" to closeStremio,
        "Close the sidebar" to YouTubeSidebar.Close, "Hide the YouTube side bar" to YouTubeSidebar.Close,
        "in YouTube, close the sidebar" to YouTubeSidebar.Close,
        "Play the first video in the sidebar" to YouTubeSidebar.Play(1),
        "play the 2nd video on the YouTube sidebar" to YouTubeSidebar.Play(2),
        "Play the 3rd one from the side bar." to YouTubeSidebar.Play(3),
        "play video number 4 in the sidebar" to YouTubeSidebar.Play(4),
        "Play the 11th video in the sidebar" to YouTubeSidebar.Play(11),
        "play the twentieth video in the sidebar" to YouTubeSidebar.Play(20),
        "scroll down in the youtube sidebar" to YouTubeSidebar.Scroll(true),
        "scroll the sidebar down" to YouTubeSidebar.Scroll(true),
        "scroll up on YouTube’s sidebar" to YouTubeSidebar.Scroll(false)
    )

    @Test fun completeRequestsPrecedeConversationAndAllPendingChoices() {
        for ((text, request) in examples) {
            assertEquals(text, request, PlayerWindowRequest.parse(text))
            assertEquals(text, ForegroundRequest.Window(request),
                ForegroundRequest.resolve(text, player = { error("track choice") }, movie = { error("movie") }))
            assertEquals(ForegroundRequest.Unclear, ForegroundRequest.resolve(text, review = true))
        }
    }

    @Test fun playingVideoAndNoChatAccountAreAllowedAtTheLocalMediaFloor() {
        for ((text, _) in examples) for (score in listOf(.45f, .65f, .79f, .90f)) {
            val v = QuietTranscript(text, score, .10f)
            assertEquals(text, VoiceTurn.Prompt(text), VoiceTurnRouter.route(v, false, false, false, media = true))
            assertTrue(text, ContinuousVoice.accept(v, true, false, ""))
            assertNull(text, ContinuousVoice.localPlayer(v))
            assertTrue(text, ContinuousVoice.briefAllowed(v, false))
            assertTrue(text, QuietDecoder.retain(v, 32_000, false, false, true, true))
            assertNull(text, ContinuousVoice.retryMode(v, true, 32_000, true, false, true))
            assertNull(text, BackgroundVoiceWindow(0L, true).accept(v, 50L, false))
            assertEquals(text, ForegroundMedia.Ordinary, ForegroundMedia.decide(v, false, true,
                ContinuousVoice.TurnPlayers(youtube), youtube, true, false, null, {false}, {null}, {false}))
        }
    }

    @Test fun silenceBusyEchoAndStaleCommandsCannotAct() {
        for (text in examples.keys) {
            val v = QuietTranscript(text, .67f, .1f)
            for (bad in listOf(v.copy(confidence = .44f), v.copy(noSpeech = .36f),
                v.copy(confidence = Float.NaN), v.copy(noSpeech = -.01f), v.copy(confidence = 1.1f))) {
                assertTrue(text, VoiceTurnRouter.route(bad, false, false, true, media = true) is VoiceTurn.Ignored)
                assertFalse(text, ContinuousVoice.accept(bad, true, true, ""))
            }
            assertTrue(VoiceTurnRouter.route(v, false, true, true) is VoiceTurn.Ignored)
            assertTrue(VoiceTurnRouter.route(v, true, false, true) is VoiceTurn.Ignored)
            assertTrue(VoiceTurnRouter.route(v, false, false, true, interruptOnly = true) is VoiceTurn.Ignored)
            assertFalse(ContinuousVoice.accept(v, true, false, "You can say $text"))
            val owner = ContinuousVoice.TurnPlayers(youtube)
            assertTrue(owner.stale(v, youtube.copy(windowId = 19)))
            assertTrue(owner.stale(v, null))
            assertFalse(owner.stale(v, youtube))
            owner.select(55)
            assertTrue(owner.stale(v, youtube))
        }
    }

    @Test fun shortScrollNeverTargetsAnUnrelatedPlayerOrStaleWindow() {
        assertEquals(YouTubeBrowse.Scroll(true), PlayerWindowRequest.focused("Scroll down", youtube))
        assertEquals(YouTubeBrowse.Scroll(false), PlayerWindowRequest.focused("Rosie, please scroll up.", youtube))
        assertNull(PlayerWindowRequest.focused("Scroll down", null))
        assertNull(PlayerWindowRequest.focused("Scroll down", PlaybackTarget(MediaApp.STREMIO, "com.stremio.twod", 18)))
        assertNull(PlayerWindowRequest.focused("Do not scroll down", youtube))
        val turn = ContinuousVoice.TurnPlayers(youtube)
        assertTrue(turn.stale(QuietTranscript("scroll down", .66f, .1f), youtube.copy(windowId = 78)))
    }

    @Test fun noAccidentalAppExitOrMixedCommands() {
        for (text in listOf("close", "Don't close YouTube", "close the YouTube comments", "say close YouTube",
            "close YouTube and buy Premium", "close Stremio and search YouTube for dogs", "close Stremio VR",
            "close the third video in the sidebar", "play the 0th video in the sidebar", "play the 11st video in the sidebar",
            "play the first ad in the sidebar", "how do I close YouTube?", "scroll down", "close the app",
            "Search YouTube for close Stremio", "close the settings sidebar", "in youtube close stremio",
            "play the first video in the sidebar then close YouTube", "close\nYouTube", "force stop YouTube")) {
            assertNull(text, PlayerWindowRequest.parse(text))
        }
    }

    @Test fun aLocalMatchDoesNotGrantOtherControlsOrConsent() {
        for (text in listOf("Assistant check Installed apps", "Assistant click Allow all", "Assistant send",
            "Assistant clear draft", "Assistant click Save reply", "Approve")) {
            val v = QuietTranscript(text, .66f, .10f)
            assertFalse(text, v.usableForControl())
            assertTrue(text, VoiceTurnRouter.route(v, false, false, true) is VoiceTurn.Ignored)
        }
        for (text in listOf("Switch to Work", "Open permissions", "Help", "Open history", "Bring up Stremio")) {
            assertTrue(text, VoiceTurnRouter.route(QuietTranscript(text, .45f, .10f),
                false, false, false, media = true) is VoiceTurn.Control)
        }
    }
}
