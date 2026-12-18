package dev.quest.assistant

import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.view.accessibility.AccessibilityNodeInfo as Node
import android.view.accessibility.AccessibilityWindowInfo as Window

/** Read one live YouTube VR panel, including beside Quest Home or Rosie.
 * The caller owns the grants, interactive window flag and cache lifecycle. */
internal object YouTubeWindowAccess {
    private const val VR = "com.google.android.apps.youtube.vr.oculus"
    private const val ROSIE = "dev.quest.assistant"
    private val shell = setOf("com.oculus.vrshell", "com.oculus.systemux")
    private val blocked = Regex(
        """settings?|permission|keyboard|input.?method|\bime\b|imeactivity|dialog|popup|password|account|sign.?in|payment|purchase""",
        RegexOption.IGNORE_CASE
    )

    internal data class Panel(
        val id: Int, val pkg: String, val focused: Boolean = false, val active: Boolean = false,
        val type: Int = Window.TYPE_APPLICATION, val system: Boolean = false,
        val safe: Boolean = true, val metadata: String = ""
    ) {
        fun eligible(): Boolean {
            if (id !in 0 until Int.MAX_VALUE || !safe || blocked.containsMatchIn(metadata)) return false
            return when (pkg) {
                VR, ROSIE -> type == Window.TYPE_APPLICATION
                in shell -> system && (type == Window.TYPE_APPLICATION || type == Window.TYPE_SYSTEM)
                else -> false
            }
        }
    }

    internal fun select(active: Panel?, panels: List<Panel>): Int? {
        if (active != null && !active.eligible()) return null
        if (panels.isEmpty()) return active?.id?.takeIf { active.pkg == VR }
        if (panels.map { it.id }.toSet().size != panels.size) return null
        val player = panels.singleOrNull { it.pkg == VR } ?: return null
        if (!player.eligible()) return null
        // Without an active root, never infer foreground ownership from visibility alone.
        val owner = if (active == null) panels.singleOrNull { it.focused }
            else panels.singleOrNull { it.id == active.id && it.pkg == active.pkg }
        if (owner?.eligible() != true) return null
        for (panel in panels) {
            if (panel.type == Window.TYPE_INPUT_METHOD) return null
            if ((panel.focused || panel.active) && !panel.eligible()) return null
            if (panel.active && panel.id != owner.id) return null
        }
        return player.id
    }

    fun root(service: MediaNavigationService): Node? = runCatching { read(service) }.getOrNull()

    private fun read(service: MediaNavigationService): Node? {
        val trusted = mutableMapOf<String, Boolean>()
        fun systemShell(pkg: String) = pkg in shell && trusted.getOrPut(pkg) {
            val info = service.packageManager.getApplicationInfo(pkg, PackageManager.ApplicationInfoFlags.of(0L))
            info.packageName == pkg && info.enabled && info.flags and ApplicationInfo.FLAG_SYSTEM != 0
        }
        // A Quest control bar may be attached to a panel. Unknown child windows may be dialogs.
        fun onlyBars(window: Window): Boolean {
            if (window.childCount > 4) return false
            for (index in 0 until window.childCount) {
                val bar = window.getChild(index) ?: return false
                val node = bar.getRoot(0) ?: return false
                val pkg = node.packageName?.toString() ?: return false
                if (node.windowId != bar.id || !systemShell(pkg) || !QuestWindowBar.identified(pkg,
                        bar.title?.toString().orEmpty(), node.className?.toString().orEmpty())) return false
            }
            return true
        }
        fun describe(node: Node, window: Window?): Panel {
            val pkg = node.packageName?.toString().orEmpty()
            val safe = node.isVisibleToUser && node.isEnabled && !node.isPassword && !node.isEditable &&
                !node.isAccessibilityDataSensitive && window?.parent == null &&
                (window == null || !window.isInPictureInPictureMode && onlyBars(window))
            val metadata = listOfNotNull(window?.title, node.className, node.viewIdResourceName).joinToString(" ")
            return Panel(node.windowId, pkg, window?.isFocused == true, window?.isActive == true,
                window?.type ?: Window.TYPE_APPLICATION, systemShell(pkg), safe, metadata)
        }

        val activeNode = service.getRootInActiveWindow(0)
        val active = activeNode?.let {
            val pkg = it.packageName?.toString()
            if (pkg != VR && pkg != ROSIE && pkg !in shell) return null
            describe(it, null).takeIf(Panel::eligible) ?: return null
        }
        val windows = service.windowsOnAllDisplays
        val panels = mutableListOf<Panel>()
        var player = activeNode?.takeIf { active?.pkg == VR }
        var count = 0
        for (index in 0 until windows.size()) {
            for (window in windows.valueAt(index)) {
                if (++count > 64 || window.type == Window.TYPE_INPUT_METHOD ||
                    window.displayId != windows.keyAt(index)) return null
                val owner = window.isActive || window.isFocused || window.id == active?.id
                if (!owner && window.type != Window.TYPE_APPLICATION) continue
                if (window.type != Window.TYPE_APPLICATION && window.type != Window.TYPE_SYSTEM) return null
                // No descendants, labels or other content from unrelated windows.
                val node = window.getRoot(0)
                if (node == null && !owner) continue
                if (node == null || node.windowId != window.id) return null
                val pkg = node.packageName?.toString()
                if (pkg != VR && !owner) continue
                if (pkg != VR && pkg != ROSIE && pkg !in shell) return null
                val panel = describe(node, window)
                if (!panel.eligible()) return null
                panels.add(panel)
                if (pkg == VR) player = node
            }
        }
        if (count != 0 && panels.isEmpty()) return null
        val selected = select(active, panels) ?: return null
        return player?.takeIf { it.windowId == selected }
    }
}
