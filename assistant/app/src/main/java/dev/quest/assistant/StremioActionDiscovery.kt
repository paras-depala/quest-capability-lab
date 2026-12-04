package dev.quest.assistant

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction
import org.json.JSONArray
import org.json.JSONObject

/** Visits fixed Stremio destinations and inventories exposed controls without invoking them. */
internal class StremioActionDiscovery(
    private val context: Context,
    private val ui: Handler,
    private val activeRoot: () -> AccessibilityNodeInfo?
) {
    private data class Run(
        val target: AppTarget,
        val allowed: () -> Boolean,
        val finished: (String, String, Boolean) -> Unit,
        val pages: JSONArray = JSONArray(),
        var previous: Inventory? = null,
        val deadline: Long = SystemClock.elapsedRealtime() + 60_000L
    )
    private data class Control(val role: String, val id: String?, val label: String?, val actions: List<String>)
    private data class Inventory(
        val nodes: Int,
        val traversalLimited: Boolean,
        val controls: Map<Control, Int>,
        val sampleTitleVisible: Boolean
    )

    private var running: Run? = null
    val active: Boolean get() = running != null

    fun start(target: AppTarget, allowed: () -> Boolean, finished: (String, String, Boolean) -> Unit): Boolean {
        if (active || target.packageName !in MediaApp.STREMIO.packages || !allowed()) return false
        val run = Run(target, allowed, finished)
        running = run
        ui.post { visit(run, StremioPage.LAUNCHER) }
        return true
    }

    fun cancel(reason: String) {
        running?.let { finish(it, reason, false) }
    }

    private fun canContinue(run: Run): Boolean {
        if (running !== run) return false
        if (!run.allowed()) {
            finish(run, "Discovery ended when permissions or headset state changed.", false)
            return false
        }
        if (SystemClock.elapsedRealtime() >= run.deadline) {
            finish(run, "Discovery reached its time limit. Partial results were saved.", true)
            return false
        }
        return true
    }

    private fun visit(run: Run, page: StremioPage) {
        if (!canContinue(run)) return
        try {
            if (page == StremioPage.LAUNCHER) {
                val result = InstalledApps(context).launch(run.target)
                if (!result.successful) {
                    note(run, page, "launcher-rejected")
                    finish(run, "Android rejected the Stremio launcher.", true)
                    return
                }
            } else {
                if (rootFor(run) == null) {
                    finish(run, "Discovery stopped when Stremio lost focus.", false)
                    return
                }
                val intent = Intent(Intent.ACTION_VIEW, Uri.parse(requireNotNull(page.uri)))
                    .setPackage(run.target.packageName).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                val handler = intent.resolveActivity(context.packageManager)
                if (handler == null || handler.packageName != run.target.packageName) {
                    note(run, page, "no-handler-in-selected-package")
                    next(run, page)
                    return
                }
                try {
                    context.startActivity(intent.setComponent(handler))
                } catch (_: android.content.ActivityNotFoundException) {
                    note(run, page, "link-rejected")
                    next(run, page)
                    return
                } catch (_: SecurityException) {
                    note(run, page, "link-rejected")
                    next(run, page)
                    return
                }
            }
            val observeUntil = SystemClock.elapsedRealtime() + 8_000L
            ui.postDelayed({ observe(run, page, observeUntil) }, 2_500L)
        } catch (_: Exception) {
            note(run, page, "inspection-unavailable")
            finish(run, "Stremio discovery ended early. Partial results were saved.", true)
        }
    }

    private fun rootFor(run: Run) = activeRoot()?.takeIf { it.packageName?.toString() == run.target.packageName }

    private fun observe(run: Run, page: StremioPage, until: Long) {
        if (!canContinue(run)) return
        try {
            val root = rootFor(run)
            if (root == null && SystemClock.elapsedRealtime() < until) {
                ui.postDelayed({ observe(run, page, until) }, 500L)
                return
            }
            if (root == null) {
                note(run, page, "dispatched-no-active-stremio-window")
                finish(run, "Android exposed no active Stremio window. Partial results were saved.", false)
                return
            }
            val inventory = inspect(root, run.target.packageName)
            if (inventory == null) {
                note(run, page, "protected-form")
                finish(run, "Discovery stopped at a protected form. Partial results were saved.", false)
                return
            }
            note(run, page, "dispatched-stremio-window-observed", inventory)
            next(run, page)
        } catch (_: Exception) {
            note(run, page, "inspection-unavailable")
            finish(run, "Stremio discovery ended early. Partial results were saved.", true)
        }
    }

    private fun next(run: Run, page: StremioPage) {
        val following = StremioPage.entries.getOrNull(page.ordinal + 1)
        if (following == null) finish(run, "Stremio action inventory saved locally.", true)
        else ui.post { visit(run, following) }
    }

    private fun inspect(root: AccessibilityNodeInfo, pkg: String): Inventory? {
        val queue = ArrayDeque<Pair<AccessibilityNodeInfo, Int>>()
        queue.add(root to 0)
        val rows = linkedMapOf<Control, Int>()
        var visited = 0
        var limited = false
        var sampleTitle = false
        while (queue.isNotEmpty()) {
            val (node, depth) = queue.removeFirst()
            visited++
            if (node.packageName?.toString() != pkg || node.windowId != root.windowId || !node.isVisibleToUser) continue
            if (node.isPassword) return null
            val labels = listOf(node.contentDescription?.toString(), if (node.isEditable) null else node.text?.toString())
            if (node.isEditable && MediaRules.unsafe(node.hintText?.toString().orEmpty()+" "+labels.first().orEmpty(),
                    node.viewIdResourceName.orEmpty())) return null
            if (labels.any { it?.trim().equals(StremioDiscoveryMetadata.SAMPLE_TITLE, ignoreCase = true) }) sampleTitle = true
            val actions = node.actionList.map { action -> actionNames[action.id] ?: "custom:${action.id}" }.distinct().sorted()
            if (node.isEnabled && actions.isNotEmpty()) {
                val control = Control(
                    StremioDiscoveryMetadata.role(node.className?.toString()),
                    StremioDiscoveryMetadata.resource(pkg, node.viewIdResourceName),
                    labels.firstNotNullOfOrNull(StremioDiscoveryMetadata::label),
                    actions
                )
                if (control in rows || rows.size < 64) rows[control] = (rows[control] ?: 0) + 1
                else limited = true
            }
            for (child in 0 until node.childCount.coerceAtMost(60)) {
                if (depth >= 14 || visited + queue.size >= 300) {
                    limited = true
                    break
                }
                node.getChild(child, 0)?.let { queue.add(it to depth + 1) }
            }
            if (node.childCount > 60) limited = true
        }
        return Inventory(visited, limited, rows, sampleTitle)
    }

    private fun note(run: Run, page: StremioPage, status: String, inventory: Inventory? = null) {
        val result = JSONObject().put("requested_page", page.name.lowercase()).put("status", status)
        if (inventory != null) {
            result.put("nodes_inspected", inventory.nodes).put("inventory_limited", inventory.traversalLimited)
                .put("sample_title_visible", inventory.sampleTitleVisible)
                .put("same_inventory_as_previous_page", run.previous?.let { it.controls == inventory.controls })
            val controls = JSONArray()
            for ((control, count) in inventory.controls) {
                controls.put(JSONObject().put("role", control.role).put("resource_id", control.id)
                    .put("known_label", control.label).put("actions", JSONArray(control.actions)).put("count", count))
            }
            result.put("controls", controls)
            run.previous = inventory
        }
        run.pages.put(result)
    }

    private fun finish(run: Run, reason: String, returnToChecks: Boolean) {
        running = null
        val version = runCatching {
            context.packageManager.getPackageInfo(run.target.packageName, PackageManager.PackageInfoFlags.of(0L)).versionName
        }.getOrNull()
        val report = JSONObject().put("schema_version", 1)
            .put("package", run.target.packageName).put("app_version", version)
            .put("device_model", Build.MODEL).put("android_version", Build.VERSION.RELEASE)
            .put("sample_title", StremioDiscoveryMetadata.SAMPLE_TITLE).put("summary", reason)
            .put("scope", "Requested pages and exposed controls. The exact destination may differ from the requested page.")
            .put("pages", run.pages)
        run.finished(report.toString(2), reason, returnToChecks)
    }

    private companion object {
        val actionNames = mapOf(
            AccessibilityAction.ACTION_CLICK.id to "click",
            AccessibilityAction.ACTION_LONG_CLICK.id to "long-click",
            AccessibilityAction.ACTION_FOCUS.id to "input-focus",
            AccessibilityAction.ACTION_CLEAR_FOCUS.id to "clear-input-focus",
            AccessibilityAction.ACTION_ACCESSIBILITY_FOCUS.id to "accessibility-focus",
            AccessibilityAction.ACTION_CLEAR_ACCESSIBILITY_FOCUS.id to "clear-accessibility-focus",
            AccessibilityAction.ACTION_SCROLL_FORWARD.id to "scroll-forward",
            AccessibilityAction.ACTION_SCROLL_BACKWARD.id to "scroll-backward",
            AccessibilityAction.ACTION_SCROLL_UP.id to "scroll-up",
            AccessibilityAction.ACTION_SCROLL_DOWN.id to "scroll-down",
            AccessibilityAction.ACTION_SCROLL_LEFT.id to "scroll-left",
            AccessibilityAction.ACTION_SCROLL_RIGHT.id to "scroll-right",
            AccessibilityAction.ACTION_SCROLL_TO_POSITION.id to "scroll-to-position",
            AccessibilityAction.ACTION_SET_TEXT.id to "set-text",
            AccessibilityAction.ACTION_IME_ENTER.id to "ime-enter",
            AccessibilityAction.ACTION_EXPAND.id to "expand",
            AccessibilityAction.ACTION_COLLAPSE.id to "collapse",
            AccessibilityAction.ACTION_DISMISS.id to "dismiss",
            AccessibilityAction.ACTION_SELECT.id to "select",
            AccessibilityAction.ACTION_SET_PROGRESS.id to "set-progress"
        )
    }
}
