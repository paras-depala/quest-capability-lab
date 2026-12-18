package dev.quest.assistant

/** Exact Quest packages. This policy never grants a new force-stop exception. */
internal enum class CloseTarget(val app: MediaApp, val pkg: String, val title: String, val names: Set<String>) {
    YOUTUBE(MediaApp.YOUTUBE, "com.google.android.apps.youtube.vr.oculus", "YouTube", setOf("youtube", "youtube vr")),
    STREMIO(MediaApp.STREMIO, "com.stremio.twod", "Stremio 2D", setOf("stremio", "stremio 2d"));

    fun canStop(elevated: Boolean, preapproved: Boolean) =
        this == STREMIO && elevated && preapproved && ShellAppPolicy.allowedName(pkg)

    private fun key(label: String) = label.trim().lowercase().replace(Regex("\\s+"), " ")

    // A Close button in the YouTube player, a dialog, a menu, or a video
    // title is not a window close. Never select an X by position.
    fun button(labels: List<String>, shell: Boolean, toolbar: List<String>, id: String): Boolean {
        val closeId = id.substringAfterLast("/").lowercase()
        val named = names.flatMap { name ->
            listOf("close $name", "close $name window", "close $name app", "quit $name", "$name, close")
        }
        val generic = setOf("close window", "close app", "quit app", "close", "x", "×")
        val words = labels.map(::key).filter(String::isNotEmpty)
        if (words.isEmpty() || words.any { it !in named && it !in generic }) return false
        if (shell) {
            if (words.any { it in named }) return true
            val titles = toolbar.map(::key).filter(String::isNotEmpty)
            return titles.isNotEmpty() && titles.all { it in names } &&
                closeId in setOf("window_close", "window_close_button", "close_window", "close_app", "close_button")
        }
        return closeId in setOf("close_app", "quit_app", "close_window", "window_close", "close_app_button") &&
            words.any { it in named || it == "close window" || it == "close app" || it == "quit app" }
    }

    fun rootTitle(title: String): Boolean {
        if (key(title) in names) return true
        if (!title.startsWith("$pkg/")) return false
        val activity = title.substringAfter('/').substringAfterLast('.')
        return activity in setOf("MainActivity", "LauncherActivity", "YouTubeActivity", "StremioActivity")
    }

    /** A filtered dump may omit a malformed or hidden panel from the geometry
     * parser. Require a live reference panel and no trace of this app or task. */
    fun gone(before: PanelGeometry, snapshot: String?): Boolean {
        if (before.packageName != pkg || snapshot == null || !snapshot.endsWith("    }\n") ||
            PanelGeometry.read(snapshot).isEmpty()) return false
        return snapshot.lineSequence().none {
            it.contains(before.id) || it.contains("$pkg/") || it == "      creatorUid: ${before.uid}" ||
                it.startsWith("         taskId=${before.task}:")
        }
    }
}
