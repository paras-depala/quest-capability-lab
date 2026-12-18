package dev.quest.assistant

import org.junit.Assert.*
import org.junit.Test

class ForegroundRequestTest {
    @Test fun directRequestsDoNotConsumeConversationState() {
        for ((text, expected) in listOf(
            "Open Wi-Fi settings" to ForegroundRequest.Device(QuestCommand.Open.WIFI),
            "Battery level" to ForegroundRequest.Device(QuestCommand.Info.BATTERY),
            "Bring up Stremio 2D" to ForegroundRequest.Launch(MediaLaunch(MediaApp.STREMIO, true)),
            "Can you launch YouTube?" to ForegroundRequest.Launch(MediaLaunch(MediaApp.YOUTUBE)),
            "Launch Netflix" to ForegroundRequest.Launch(MediaLaunch(MediaApp.NETFLIX))
        )) {
            assertEquals(text, expected, ForegroundRequest.resolve(text,
                player = { error("Unexpected player lookup") }, movie = { error("Unexpected movie lookup") }))
        }
    }

    @Test fun voiceAndTypedDestinationsAgreeBeforeDeviceShortcuts() {
        for (text in listOf("Open history", "Open tools", "Open device control", "Open headset controls")) {
            val action = ForegroundRequest.resolve(text)
            assertTrue(text, action is ForegroundRequest.Navigate)
            val turn = VoiceTurnRouter.route(QuietTranscript(text, .96f, .04f), false, false, true)
            assertEquals(text, VoiceTurn.Control((action as ForegroundRequest.Navigate).command), turn)
            assertEquals(turn, VoiceTurnRouter.route(QuietTranscript(text, .65f, .04f), false, false, true))
            assertTrue(VoiceTurnRouter.route(QuietTranscript(text, .44f, .04f), false, false, true) is VoiceTurn.Ignored)
        }
    }

    @Test fun explicitPlayerAndConversationRequestsHaveTheSameOrdering() {
        assertEquals(ForegroundRequest.Follow(MediaConversation.Control(PlaybackControl.PAUSE)),
            ForegroundRequest.resolve("Pause the video"))
        assertTrue(ForegroundRequest.resolve("Make Stremio 50% bigger") is ForegroundRequest.Follow)
        assertTrue(ForegroundRequest.resolve("Play Breaking Bad season 1 episode 1 in Stremio 2D") is ForegroundRequest.Media)
        assertEquals(ForegroundRequest.Chat, ForegroundRequest.resolve("Tell me a bedtime story"))
        assertEquals(ForegroundRequest.Chat, ForegroundRequest.resolve("Why do people open Stremio?"))
        val follow = PlayerCommand(PlayerOp.BACK)
        assertEquals(ForegroundRequest.Follow(follow), ForegroundRequest.resolve("The previous one",
            player = { follow }, movie = { error("Do not consume movie choice") }))
    }

    @Test fun movieChoiceIsConsultedOnceAndUnclearMediaNeverBecomesChat() {
        val media = MediaRequest(MediaApp.STREMIO, "Sample", true, false)
        var calls = 0
        assertEquals(ForegroundRequest.Media(media),
            ForegroundRequest.resolve("The newer one", movie = { calls++; media }))
        assertEquals(1, calls)
        assertEquals(ForegroundRequest.Unclear, ForegroundRequest.resolve("Open YouTube", media, review = true))
        assertEquals(ForegroundRequest.Unclear,
            ForegroundRequest.resolve("Recognized episode", media.copy(confirmAppName = true)))
    }
}
