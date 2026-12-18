package dev.quest.assistant

import android.accessibilityservice.AccessibilityServiceInfo
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo as Node
import android.view.accessibility.AccessibilityWindowInfo as Window

/** Main thread only. A temporary window inventory permits one explicitly
 * named panel to be addressed beside Rosie. No event subscription or gestures. */
internal class MediaCloseAccess(private val service: MediaNavigationService, private val target: CloseTarget) {
    private val flag = AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
    private var added = false
    private val trustedBars = setOf("com.oculus.vrshell", "com.oculus.systemux").filter { pkg ->
        runCatching {
            val info = service.packageManager.getApplicationInfo(pkg, PackageManager.ApplicationInfoFlags.of(0L))
            info.packageName == pkg && info.enabled && info.flags and ApplicationInfo.FLAG_SYSTEM != 0
        }.getOrDefault(false)
    }

    data class Id(val display: Int, val window: Int)
    data class Control(val owner: Id, val path: List<Int>, val action: Int, val resource: String,
                       val identified: Boolean = false)
    data class Frame(val panel: Id?, val control: Control?, val visible: Set<Id>, val complete: Boolean) {
        fun gone(original: Id) = complete && visible.isNotEmpty() && panel == null && original !in visible
        // Known, independently identified controls can be acted on despite
        // an unreadable unrelated app. Absence still requires a full inventory.
        val actionable get() = panel != null && panel in visible && control != null &&
            control.owner in visible && (complete || control.identified)
        fun confirms(before: Frame) = actionable && before.actionable &&
            panel == before.panel && control == before.control && visible == before.visible
    }
    private data class Entry(val id: Id, val info: Window, val root: Node)
    private data class Effect(val key: Control, val node: Node)

    fun open() {
        val info = service.serviceInfo
        if (info.flags and flag == 0) {
            added = true
            info.flags = info.flags or flag
            service.serviceInfo = info
        }
    }

    fun restore() {
        if (!added) return
        val info = service.serviceInfo
        info.flags = info.flags and flag.inv()
        service.serviceInfo = info
        added = false
    }

    private fun current() = MediaNavigation.closeService() === service

    fun observe(verify: Boolean = false): Frame? = read(verify)?.first

    fun dispatch(before: Frame, allowed: () -> Boolean): Boolean {
        if (!before.actionable || !allowed()) return false
        val (fresh, effect) = read(false) ?: return false
        if (!fresh.confirms(before) || effect == null || !current() || !allowed()) return false
        return effect.node.performAction(effect.key.action)
    }

    private fun read(verify: Boolean): Pair<Frame, Effect?>? {
        if (!current()) return null
        service.clearCache()
        val windows = service.windowsOnAllDisplays
        val visible = mutableSetOf<Id>()
        val entries = mutableListOf<Entry>()
        val bars = mutableListOf<Entry>()
        var complete = true
        var count = 0
        for (index in 0 until windows.size()) {
            for (window in windows.valueAt(index)) {
                if (++count > 64) return null
                if (window.type != Window.TYPE_APPLICATION && window.type != Window.TYPE_SYSTEM) continue
                val id = Id(windows.keyAt(index), window.id)
                if (!visible.add(id)) return null
                // Fetch only package identity for unrelated windows, without descendants.
                val root = window.getRoot(0)
                if (root == null || root.windowId != window.id || root.packageName == null) {
                    if (window.type == Window.TYPE_APPLICATION) {
                        if (target.rootTitle(window.title?.toString().orEmpty()))
                            return Frame(null, null, visible, false) to null
                        complete = false
                    }
                    continue
                }
                val pkg = root.packageName.toString()
                if ((pkg in target.app.packages || target == CloseTarget.STREMIO && pkg.startsWith("com.stremio.")) &&
                    pkg != target.pkg) return Frame(null, null, visible, false) to null
                if (pkg == target.pkg) {
                    if (window.type != Window.TYPE_APPLICATION || window.parent != null ||
                        window.isInPictureInPictureMode || !root.isVisibleToUser) return null
                    entries.add(Entry(id, window, root))
                } else if (!verify && pkg in trustedBars && root.isVisibleToUser &&
                    QuestWindowBar.identified(pkg, window.title?.toString().orEmpty(), root.className?.toString().orEmpty()))
                    bars.add(Entry(id, window, root))
            }
        }
        if (visible.isEmpty()) return null
        if (entries.size > 1) return Frame(null, null, visible, false) to null
        val panel = entries.singleOrNull()
        if (panel == null || verify) return Frame(panel?.id, null, visible, complete) to null
        if (panel.root.isPassword || panel.root.isEditable) return null
        // Never dismiss a dialog or skip an unknown window in the panel hierarchy.
        for (index in 0 until panel.info.childCount) {
            val child = panel.info.getChild(index) ?: return null
            if (bars.none { it.id == Id(child.displayId, child.id) }) return null
        }
        val dismiss = Node.AccessibilityAction.ACTION_DISMISS.id
        val root = panel.root
        val title = panel.info.title?.toString().orEmpty()
        if (root.isEnabled && root.actionList.any { it.id == dismiss } && target.rootTitle(title) &&
            (root.isDismissable || title.startsWith(target.pkg + "/"))) {
            val key = Control(panel.id, emptyList(), dismiss, "", true)
            return Frame(panel.id, key, visible, complete) to Effect(key, root)
        }
        val controls = mutableListOf<Effect>()
        val until = SystemClock.elapsedRealtime() + 650L
        for (bar in bars) {
            if (!collect(bar, true, controls, until)) return null
        }
        if (controls.isEmpty() && !collect(panel, false, controls, until)) return null
        if (controls.size > 1 || SystemClock.elapsedRealtime() > until) return null
        val effect = controls.singleOrNull()
        return Frame(panel.id, effect?.key, visible, complete) to effect
    }

    private fun collect(entry: Entry, isShell: Boolean, found: MutableList<Effect>, until: Long): Boolean {
        val pkg = entry.root.packageName.toString()
        val items = mutableListOf<QuestWindowBar.Item>()
        val refs = mutableListOf<Node>()
        val paths = mutableListOf<List<Int>>()
        fun visit(node: Node, path: List<Int>, parent: Int): Boolean {
            if (items.size >= 250 || path.size > 22 || node.childCount > 90 ||
                SystemClock.elapsedRealtime() > until) return false
            if (node.packageName?.toString() != pkg || node.windowId != entry.id.window) return false
            if (!node.isVisibleToUser || node.isPassword || node.isEditable) return true
            val index = items.size
            val labels = listOfNotNull(node.contentDescription, node.text, node.paneTitle)
                .map { it.toString() }.filter { it.isNotBlank() }
            val enabled = node.isEnabled && node.actionList.any { it.id == Node.ACTION_CLICK }
            items.add(QuestWindowBar.Item(parent, labels, node.viewIdResourceName.orEmpty(), node.isClickable, enabled))
            refs.add(node)
            paths.add(path)
            for (i in 0 until node.childCount) {
                if (!visit(node.getChild(i, 0) ?: return false, path + i, index)) return false
            }
            return true
        }
        if (isShell) {
            if (!visit(entry.root, emptyList(), -1)) return false
        } else {
            // Only look up dedicated app-close IDs in the selected media app.
            // Do not walk its player, recommendations or other content.
            val ids = listOf("close_app", "quit_app", "close_window", "window_close", "close_app_button")
            for ((i, id) in ids.withIndex()) {
                if (SystemClock.elapsedRealtime() > until) return false
                val matches = entry.root.findAccessibilityNodeInfosByViewId("$pkg:id/$id")
                if (matches.size > 1) return false
                val button = matches.singleOrNull() ?: continue
                if (!visit(button, listOf(i), -1)) return false
            }
        }
        for (index in QuestWindowBar.matches(items, target, isShell)) {
            val key = Control(entry.id, paths[index], Node.ACTION_CLICK, items[index].resource, true)
            found.add(Effect(key, refs[index]))
        }
        return true
    }
}
