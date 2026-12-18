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
    private val shell = "com.oculus.vrshell"
    private val trustedShell = runCatching {
        val info = service.packageManager.getApplicationInfo(shell, PackageManager.ApplicationInfoFlags.of(0L))
        info.packageName == shell && info.enabled && info.flags and ApplicationInfo.FLAG_SYSTEM != 0
    }.getOrDefault(false)

    data class Id(val display: Int, val window: Int)
    data class Control(val owner: Id, val path: List<Int>, val action: Int, val resource: String)
    data class Frame(val panel: Id?, val control: Control?, val visible: Set<Id>, val complete: Boolean) {
        fun gone(original: Id) = complete && visible.isNotEmpty() && panel == null && original !in visible
        fun confirms(before: Frame) = complete && before.complete && panel != null && control != null &&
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
        if (before.control == null || !allowed()) return false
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
                    if (window.type == Window.TYPE_APPLICATION) complete = false
                    continue
                }
                val pkg = root.packageName.toString()
                if ((pkg in target.app.packages || target == CloseTarget.STREMIO && pkg.startsWith("com.stremio.")) &&
                    pkg != target.pkg) return Frame(null, null, visible, false) to null
                if (pkg == target.pkg) {
                    if (window.type != Window.TYPE_APPLICATION || window.parent != null ||
                        window.isInPictureInPictureMode || !root.isVisibleToUser) return null
                    entries.add(Entry(id, window, root))
                } else if (!verify && trustedShell && pkg == shell && root.isVisibleToUser)
                    bars.add(Entry(id, window, root))
            }
        }
        if (visible.isEmpty()) return null
        if (entries.size > 1) return Frame(null, null, visible, false) to null
        val panel = entries.singleOrNull()
        if (panel == null || verify) return Frame(panel?.id, null, visible, complete) to null
        if (panel.info.childCount != 0 || panel.root.isPassword || panel.root.isEditable) return null
        val controls = mutableListOf<Effect>()
        val until = SystemClock.elapsedRealtime() + 650L
        for (bar in bars) {
            if (!collect(bar, true, controls, until)) return null
        }
        if (controls.isEmpty()) {
            val dismiss = Node.AccessibilityAction.ACTION_DISMISS.id
            val root = panel.root
            if (root.isEnabled && root.isDismissable && root.actionList.any { it.id == dismiss } &&
                target.rootTitle(panel.info.title?.toString().orEmpty())) {
                controls.add(Effect(Control(panel.id, emptyList(), dismiss, ""), root))
            } else if (!collect(panel, false, controls, until)) return null
        }
        if (controls.size > 1 || SystemClock.elapsedRealtime() > until) return null
        val effect = controls.singleOrNull()
        return Frame(panel.id, effect?.key, visible, complete) to effect
    }

    private fun collect(entry: Entry, isShell: Boolean, found: MutableList<Effect>, until: Long): Boolean {
        val pkg = if (isShell) shell else target.pkg
        var count = 0
        fun visit(node: Node, path: List<Int>, parent: Node?): Boolean {
            if (++count > 250 || path.size > 22 || node.childCount > 90 ||
                SystemClock.elapsedRealtime() > until) return false
            if (node.packageName?.toString() != pkg || node.windowId != entry.id.window) return false
            if (!node.isVisibleToUser || node.isPassword || node.isEditable) return true
            if (node.isEnabled && node.isClickable && node.actionList.any { it.id == Node.ACTION_CLICK }) {
                val labels = listOfNotNull(node.contentDescription, node.text).map { it.toString() }
                val resource = node.viewIdResourceName.orEmpty()
                val toolbar = if (isShell && parent != null)
                    listOfNotNull(parent.paneTitle, parent.contentDescription).map { it.toString() } else emptyList()
                if (target.button(labels, isShell, toolbar, resource))
                    found.add(Effect(Control(entry.id, path, Node.ACTION_CLICK, resource), node))
            }
            for (i in 0 until node.childCount) {
                val child = node.getChild(i, 0) ?: return false
                if (!visit(child, path + i, node)) return false
            }
            return true
        }
        return visit(entry.root, emptyList(), null)
    }
}
