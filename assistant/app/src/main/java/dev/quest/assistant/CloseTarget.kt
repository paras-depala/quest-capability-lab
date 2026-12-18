package dev.quest.assistant

/** Exact Quest packages. This policy never grants a new force-stop exception. */
internal enum class CloseTarget(val app: MediaApp, val pkg: String, val title: String, val names: Set<String>) {
    YOUTUBE(MediaApp.YOUTUBE, "com.google.android.apps.youtube.vr.oculus", "YouTube", setOf("youtube", "youtube vr")),
    STREMIO(MediaApp.STREMIO, "com.stremio.twod", "Stremio 2D", setOf("stremio", "stremio 2d"));

    fun canStop(elevated: Boolean, preapproved: Boolean) =
        this == STREMIO && elevated && preapproved && ShellAppPolicy.allowedName(pkg)

    private fun key(label: String) = label.trim().lowercase().replace(Regex("\\s+"), " ")
    private val named = names.flatMap { name ->
        listOf("close $name", "close $name window", "close $name app", "quit $name", "$name, close")
    }.toSet()
    private val closeLabels = setOf("close window", "close app", "quit app", "close")
    private val icons = setOf("x", "×")

    // A Close button in the YouTube player, a dialog, a menu, or a video
    // title is not a window close. Never select an X by position.
    fun button(labels: List<String>, shell: Boolean, toolbar: List<String>, id: String): Boolean {
        val closeId = id.substringAfterLast("/").lowercase()
        val words = labels.map(::key).filter(String::isNotEmpty)
        if (words.isEmpty() || words.any { it !in named && it !in closeLabels && it !in icons }) return false
        if (shell) {
            val titles = toolbar.map(::key).filter(String::isNotEmpty)
            if (titles.any { it !in names }) return false
            if (words.any { it in named }) return true
            // Horizon Compose controls can have no Android resource ID. In
            // that case require an actual close label and a separate app title.
            return titles.isNotEmpty() && (closeId.isBlank() && words.any { it in closeLabels } ||
                closeId in setOf("window_close", "window_close_button", "close_window", "close_app", "close_button"))
        }
        return closeId in setOf("close_app", "quit_app", "close_window", "window_close", "close_app_button") &&
            words.any { it in named || it == "close window" || it == "close app" || it == "quit app" }
    }

    fun rootTitle(title: String): Boolean {
        if (key(title) in names) return true
        if (this == YOUTUBE && title == "$pkg/com.google.android.apps.youtube.vr.activities.YouTubeVrPanel2Activity")
            return true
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

/** Only the two observed system activities have a toolbar interpretation.
 * Window association comes from labels in one control group, never screen placement. */
internal object QuestWindowBar {
    private val activities = mapOf(
        "com.oculus.vrshell" to "com.oculus.panelapp.controlbar.ControlBarActivity",
        "com.oculus.systemux" to "com.oculus.panelapp.activetaskbar.ActiveTaskBarActivity"
    )
    fun identified(pkg: String, title: String, rootClass: String): Boolean {
        val activity = activities[pkg] ?: return false
        return title == "$pkg/$activity" || title == activity || rootClass == activity
    }

    data class Item(val parent: Int, val labels: List<String>, val resource: String = "",
                    val clickable: Boolean = false, val enabled: Boolean = true)

    /** Non-clickable child icons can label their enclosing button. A generic
     * close label must have an unambiguous title in that same row. */
    fun matches(items: List<Item>, target: CloseTarget, shell: Boolean): List<Int> {
        val children = items.indices.groupBy { items[it].parent }
        fun labels(i: Int, depth: Int): List<String> {
            val node = items[i]
            return node.labels + if (depth == 0) emptyList() else children[i].orEmpty()
                .filterNot { items[it].clickable }.flatMap { labels(it, depth - 1) }
        }
        return items.indices.filter { i ->
            val node = items[i]
            if (!node.clickable || !node.enabled) return@filter false
            val words = labels(i, 2)
            if (!shell) return@filter target.button(words, false, emptyList(), node.resource)
            var branch = i
            var parent = node.parent
            // Cross only single-child wrappers, never another group of actions.
            while (parent >= 0 && !items[parent].clickable && items[parent].labels.isEmpty() &&
                children[parent]?.size == 1) {
                branch = parent
                parent = items[parent].parent
            }
            val titles = if (parent < 0 || items[parent].clickable) emptyList() else
                items[parent].labels + children[parent].orEmpty().filter { it != branch && !items[it].clickable }
                    .flatMap { labels(it, 1) }
            target.button(words, true, titles, node.resource)
        }
    }
}
