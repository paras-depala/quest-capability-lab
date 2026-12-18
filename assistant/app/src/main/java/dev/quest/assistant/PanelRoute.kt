package dev.quest.assistant

import java.util.Locale

/** Each entry points to a fixed panel feature. No arbitrary views, URLs or approval commands. */
internal enum class PanelRoute(val label: String, vararg val aliases: String) {
    HOME("Full window", "Open full window", "Assistant", "Assistant window"),
    MENU("Menu", "Main menu"),
    TOOLS("Tools"),
    HISTORY("History", "Chat history", "Navigation", "Recent chats"),
    HEADSET("Headset controls", "Quest controls"),
    ACCOUNT("Account", "Account and model", "Account model", "Model settings"),
    SETTINGS("Settings", "Avatar settings", "Rosie settings"),
    PERMISSIONS("Permissions", "Custom access", "Session permissions", "Native tools"),
    VISION("Vision", "Capture"),
    MICROPHONE("Mic test", "Microphone test"),
    VOICE("Voice setup"),
    PREVIEW("Hear Rosie"),
    DETAILS("Session details"),
    MEDIA("Media setup", "Media", "Media navigation"),
    DEVICE("Device control", "Shizuku", "Shizuku connection", "Shell app control", "Wireless ADB"),
    BRIDGE("Quest bridge"),
    CHECKS("Acceptance checks", "Checks"),
    // These require a deliberate UI command such as “Assistant click Save reply”.
    SAVE("Save reply"),
    DOWNLOAD("Save reply to Downloads"),
    OFFICIAL("Official ChatGPT", "Open official ChatGPT"),
    GPTS("GPTs"), IMAGES("Images"), CODEX("Codex");

    companion object {
        private val labels = entries.flatMap { route ->
            (listOf(route.label) + route.aliases).map { it.lowercase(Locale.ROOT) to route }
        }.toMap()
        private val request = Regex(
            "(?:(?:hey )?(?:rosie|(?:quest )?assistant),? )?(?:(?:could|can|would) you )?(?:please )?" +
                "(?:open|show(?: me)?|bring up|pull up|go to) (?:the |my )?([a-z ]+?)(?:,? please)?[.!?]?"
        )
        fun from(command: UiSpeech): PanelRoute? {
            if (command.value.isNotEmpty()) return null
            return when (command.verb) {
                "calibrate" -> VOICE.takeIf { command.target.isEmpty() }
                "click" -> labels[command.target.trim().lowercase(Locale.ROOT)]
                else -> null
            }
        }

        fun spoken(text: String): UiSpeech? {
            if (text.length > 120) return null
            val key = text.trim().lowercase(Locale.ROOT).replace(Regex(" +"), " ")
            val label = request.matchEntire(key)?.groupValues?.get(1) ?: return null
            val route = labels[label] ?: return null
            return when (route) {
                SAVE, DOWNLOAD, OFFICIAL, GPTS, IMAGES, CODEX -> null
                else -> UiSpeech("click", route.label)
            }
        }
    }
}

internal data class PanelScope(
    val epoch: Long, val operation: Long, val account: String?, val thread: String,
    val mode: String, val voice: Boolean, val reply: Long
)

/** Main thread. Claim on delivery, consume at first focus. Stop invalidates either stage. */
internal class PendingPanelRoute {
    private data class Ticket(val id: String, val route: PanelRoute, val scope: PanelScope,
                              val issued: Long, var claimed: Boolean = false)
    private var pending: Ticket? = null

    fun issue(id: String, route: PanelRoute, scope: PanelScope, now: Long) {
        pending = Ticket(id, route, scope, now)
    }

    fun cancel(id: String? = null) {
        if (id == null || pending?.id == id) pending = null
    }

    private fun valid(id: String, scope: PanelScope, now: Long): Ticket? {
        val ticket = pending?.takeIf { it.id == id } ?: return null
        if (ticket.scope == scope && now - ticket.issued in 0L..8_000L) return ticket
        pending = null
        return null
    }

    fun claim(id: String, scope: PanelScope, now: Long): Boolean {
        val ticket = valid(id, scope, now)?.takeUnless { it.claimed } ?: return false
        ticket.claimed = true
        return true
    }

    fun take(id: String, scope: PanelScope, now: Long): PanelRoute? {
        val ticket = valid(id, scope, now)?.takeIf { it.claimed } ?: return null
        pending = null
        return ticket.route
    }
}
