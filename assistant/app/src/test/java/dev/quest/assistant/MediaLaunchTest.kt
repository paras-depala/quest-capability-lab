package dev.quest.assistant

import org.junit.Assert.*
import org.junit.Test

class MediaLaunchTest {
    private fun route(phrase: String, score: Float = .93f, silence: Float = .08f,
                      modal: Boolean = false, busy: Boolean = false, stopOnly: Boolean = false) =
        VoiceTurnRouter.route(QuietTranscript(phrase, score, silence), modal, busy, false, stopOnly)

    @Test fun standaloneLaunchesWorkWithNoChatAndBeforeGenericAssistantClicks() {
        val phrases = mapOf(
            MediaApp.STREMIO to listOf("Bring up Stremio", "Bring Stremio up, please.",
                "Hey Rosie, could you please open the Streamio app for me?",
                "Assistant, open Stromio", "Switch back to Stream I O", "Pull up Stream Yo",
                "I'd like to open up Stremio.", "Take me back to Stremio"),
            MediaApp.YOUTUBE to listOf("Launch YouTube", "Open You Tube", "Start the YouTube app",
                "Hey Quest Assistant, open YouTube!", "Can you bring YouTube up for me?"),
            MediaApp.NETFLIX to listOf("Open Netflix", "Please load up Netflix now.")
        )
        for ((app, requests) in phrases) for (text in requests) {
            assertEquals(text, MediaLaunch(app), MediaLaunch.parse(text))
            val variant = if (app == MediaApp.STREMIO) "2d" else ""
            assertEquals(text, VoiceTurn.Control(UiSpeech("open media", app.name, variant)), route(text))
        }
    }

    @Test fun continuousRoomLaunchKeepsControlScoreSilenceAndEchoGuards() {
        for (text in listOf("Bring up Stremio", "Assistant open YouTube", "Launch the Netflix app",
            "Rosie, pull up Streamio 2D")) {
            val clear = QuietTranscript(text, .90f, .10f)
            for (media in listOf(true, false)) {
                assertTrue(text, ContinuousVoice.accept(clear, media, false, ""))
                assertTrue(text, ContinuousVoice.accept(clear.copy(confidence = .79f), media, false, ""))
                assertTrue(text, ContinuousVoice.accept(clear.copy(confidence = .45f), media, false, ""))
                assertFalse(text, ContinuousVoice.accept(clear.copy(confidence = .44f), media, false, ""))
                assertFalse(text, ContinuousVoice.accept(clear, media, false, "I heard $text."))
                assertEquals(MediaLaunch.parse(text)!!.command(), VoiceUiWords.natural(ContinuousVoice.clean(text), false))
            }
            assertFalse(text, ContinuousVoice.accept(clear.copy(noSpeech = .36f), true, false, ""))
        }
    }

    @Test fun otherAppNamesRemainBoundToTheWholeDiscoveryRequest() {
        assertEquals("virtual desktop", MediaLaunch.requestedName("Can you bring up Virtual Desktop please?"))
        assertNull(MediaLaunch.parse("Can you bring up Virtual Desktop please?"))
        assertNull(MediaLaunch.requestedName("Don't open Virtual Desktop"))
        assertNotEquals("virtual desktop", MediaLaunch.requestedName("Launch Virtual Desktop and buy a game"))
    }

    @Test fun bareAndExplicitStremioAlwaysChooseTheSame2DLauncher() {
        for (text in listOf("Open Stremio", "Bring up Stremio 2D", "Please open Stream IO two D",
            "Open Stremio2D", "Start Strem U2D", "Launch the Stromio-2D application.")) {
            assertEquals(text, MediaLaunch(MediaApp.STREMIO, true), MediaLaunch.parse(text))
            assertEquals(text, VoiceTurn.Control(UiSpeech("open media", "STREMIO", "2d")), route(text))
        }
    }

    @Test fun aLaunchRequiresClearSpeechAndTheRightContext() {
        val text = "Bring up Stremio"
        assertTrue(route(text, .44f) is VoiceTurn.Ignored)
        assertEquals(route(text), route(text, .45f))
        assertEquals(route(text), route(text, .79f))
        assertTrue(route(text, 1.1f) is VoiceTurn.Ignored)
        assertTrue(route(text, silence = -.1f) is VoiceTurn.Ignored)
        assertTrue(VoiceTurnRouter.route(QuietTranscript(text, .9f, .40f),
            false, false, false, media = true) is VoiceTurn.Ignored)
        assertTrue(route(text, silence = .55f) is VoiceTurn.Ignored)
        assertTrue(route(text, modal = true) is VoiceTurn.Ignored)
        assertTrue(route("Assistant open YouTube", modal = true) is VoiceTurn.Ignored)
        assertTrue(route(text, busy = true) is VoiceTurn.Ignored)
        assertTrue(route(text, stopOnly = true) is VoiceTurn.Ignored)
    }

    @Test fun rejectTitlesMentionedActionsAndSensitiveOrAmbiguousTargets() {
        for (text in listOf("Stremio", "Open stream", "Launch Stream U", "Open Steam", "Open Stremio VR",
            "Open Stremio settings", "Open YouTube Premium", "Bring up YouTube account",
            "Sign in to Netflix", "Open Netflix and subscribe", "Bring up Stremio to rent a movie",
            "Open Stremio and launch YouTube", "Do not open Stremio", "I said open YouTube",
            "Can you explain how to open Stremio?", "If I say open Stremio", "Open Stremio tomorrow",
            "Open stream.io", "Open https://youtube.com", "Open \"Stremio\"", "Open\nYouTube",
            "Search YouTube for open Stremio", "Play Stremio on YouTube", "Show me the player controls",
            "Bring up the player controls", "Play Overlord S1E1 in Streamio 2D")) {
            assertNull(text, MediaLaunch.parse(text))
            assertNotEquals(text, "open media", (route(text) as? VoiceTurn.Control)?.command?.verb)
        }
        assertTrue(route("Search YouTube for open Stremio") is VoiceTurn.Media)
        assertTrue(route("Play Overlord S1E1 in Streamio 2D") is VoiceTurn.Media)
    }
}
