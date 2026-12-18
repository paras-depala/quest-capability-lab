package dev.quest.assistant

import org.junit.Assert.*
import org.junit.Test

class PanelRouteTest {
    private val scope = PanelScope(7L, 40L, "owner", "thread", "Chat", true, 5L)

    @Test fun explicitRequestsResolveTheSameLocalPageWithOrWithoutAnAccount() {
        for ((phrase, route) in listOf(
            "Open menu" to PanelRoute.MENU, "Open tools" to PanelRoute.TOOLS,
            "Show me the chat history." to PanelRoute.HISTORY,
            "Hey Rosie, could you please bring up my history?" to PanelRoute.HISTORY,
            "Assistant open avatar settings" to PanelRoute.SETTINGS,
            "Go to account and model" to PanelRoute.ACCOUNT,
            "Open custom access" to PanelRoute.PERMISSIONS, "Open vision" to PanelRoute.VISION,
            "Open device control" to PanelRoute.DEVICE, "Open media navigation" to PanelRoute.MEDIA,
            "Open headset controls" to PanelRoute.HEADSET, "Open session details" to PanelRoute.DETAILS
        )) {
            val command = requireNotNull(PanelRoute.spoken(phrase)) { phrase }
            assertEquals(phrase, route, PanelRoute.from(command))
            for (connected in listOf(true, false)) {
                val result = VoiceTurnRouter.route(QuietTranscript(phrase, .92f, .08f), false, false, connected)
                assertEquals(phrase, VoiceTurn.Control(command), result)
            }
        }
        for (route in PanelRoute.entries) {
            for (name in listOf(route.label) + route.aliases)
                assertEquals(name, route, PanelRoute.from(UiSpeech("click", name)))
        }
    }

    @Test fun noArbitraryClickOrActionAndNoNavigationBelowTheLocalFloor() {
        for (text in listOf("History", "Tell me how to open tools", "Please don't open history",
            "Open history and send", "Open history\nopen tools", "Open settings://voice", "Open ChatGPT",
            "Open new chat", "Open delete local chat", "Open approve", "Open buy now", "Open billing",
            "Open save reply to Downloads", "Open https://example.org", "Run automatic checks",
            "Search YouTube for open history", "Open account and upgrade", "Open settings? Pay now")) {
            assertNull(text, PanelRoute.spoken(text))
        }
        assertNull(PanelRoute.from(UiSpeech("click", "Send")))
        assertNull(PanelRoute.from(UiSpeech("type", "Settings", "secret")))
        assertNull(PanelRoute.from(UiSpeech("click", "Menu", "approve")))
        assertNull(VoiceUiWords.natural("bring up history", true))
        val low = QuietTranscript("Open tools", .55f, .08f)
        assertEquals(VoiceTurn.Control(UiSpeech("click", "Tools")), VoiceTurnRouter.route(low, false, false, true))
        assertTrue(VoiceTurnRouter.route(low.copy(confidence = .44f), false, false, true) is VoiceTurn.Ignored)
        assertTrue(VoiceTurnRouter.route(QuietTranscript("Open tools", .94f, .08f), false, true, true) is VoiceTurn.Ignored)
    }

    @Test fun exportingAndBrowserDestinationsRequireAnExplicitUiCommand() {
        for (route in listOf(PanelRoute.SAVE, PanelRoute.DOWNLOAD, PanelRoute.OFFICIAL,
                PanelRoute.GPTS, PanelRoute.IMAGES, PanelRoute.CODEX)) {
            assertNull(PanelRoute.spoken("Show me " + route.label))
            val command = VoiceUiWords.natural("Assistant click " + route.label, false)
            assertEquals(route, PanelRoute.from(requireNotNull(command)))
        }
    }

    @Test fun explicitSystemPagesRemainQuestCommands() {
        for (phrase in listOf("Open Quest settings", "Open headset settings", "Open device settings",
                "Open Bluetooth settings", "Show me the display controls")) {
            assertNull(phrase, PanelRoute.spoken(phrase))
            assertNotNull(phrase, QuestCommand.parse(phrase))
            val answer = VoiceTurnRouter.route(QuietTranscript(phrase, .92f, .08f), false, false, false)
            assertEquals(phrase, VoiceTurn.Prompt(phrase), answer)
        }
        val request = QuietTranscript("Bring up history", .94f, .07f)
        assertTrue(VoiceTurnRouter.route(request, true, false, true) is VoiceTurn.Ignored)
        assertTrue(VoiceTurnRouter.route(request, false, false, true, interruptOnly = true) is VoiceTurn.Ignored)
    }

    @Test fun oneUseRequiresBothGenuineDeliveryAndFreshFocus() {
        val pending = PendingPanelRoute()
        pending.issue("first", PanelRoute.HISTORY, scope, 100)
        assertNull(pending.take("first", scope, 101))
        assertFalse(pending.claim("fake", scope, 102))
        assertTrue(pending.claim("first", scope, 103))
        assertFalse(pending.claim("first", scope, 104))
        assertNull(pending.take("fake", scope, 105))
        assertEquals(PanelRoute.HISTORY, pending.take("first", scope, 106))
        assertNull(pending.take("first", scope, 107))
        assertFalse(pending.claim("first", scope, 108))
    }

    @Test fun stopPauseSupersessionExpiryAndContextChangesInvalidateTheRoute() {
        val pending = PendingPanelRoute()
        fun prepare() {
            pending.issue("token", PanelRoute.TOOLS, scope, 100)
            assertTrue(pending.claim("token", scope, 101))
        }
        prepare()
        pending.cancel()
        assertNull(pending.take("token", scope, 102))
        prepare()
        pending.cancel("token")
        assertNull(pending.take("token", scope, 102))
        prepare()
        pending.issue("new", PanelRoute.MENU, scope, 102)
        assertNull(pending.take("token", scope, 103))
        pending.cancel("token")
        assertTrue(pending.claim("new", scope, 104))
        assertNull(pending.take("new", scope, 9_000))
        for (changed in listOf(scope.copy(epoch = 9), scope.copy(operation = 42), scope.copy(voice = false),
                scope.copy(thread = "other"), scope.copy(mode = "Work"), scope.copy(account = null),
                scope.copy(reply = 6))) {
            prepare()
            assertNull(pending.take("token", changed, 102))
            assertNull(pending.take("token", scope, 103))
        }
    }
}
