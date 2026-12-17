package dev.quest.assistant

import java.util.Base64
import kotlin.math.abs
import kotlin.math.roundToInt

/** Private pipe peer for check-panel-resize.py. Only the host's redacted JSON is a report. */
private class PanelCheck(private val uid: Int) {
    private val pkg = "com.stremio.twod"
    private val input = System.`in`.bufferedReader(Charsets.US_ASCII)
    private var before: PanelGeometry? = null
    private var latest: PanelGeometry? = null
    private var attempted = false
    private var accepted = false

    private fun request(command: String): String? {
        println(command)
        System.out.flush()
        return input.readLine()
    }

    private fun snapshot(): String? {
        latest = null
        val data = request(WindowTransport.SNAPSHOT_COMMAND) ?: return null
        if (data == "-" || data.length > 350_000) return null
        val raw = Base64.getDecoder().decode(data).toString(Charsets.UTF_8)
        val filtered = WindowTransport.snapshot(raw) ?: return null
        latest = PanelGeometry.find(filtered, pkg, uid)
        return filtered
    }

    private fun sample(stage: String, panel: PanelGeometry) {
        val x = (panel.metresWide * 1000).roundToInt()
        val y = (panel.metresHigh * 1000).roundToInt()
        println("$stage ${panel.width} ${panel.height} $x $y")
    }

    private fun enlarge(id: String, w: Int, h: Int): Boolean {
        val first = before ?: return false
        if (attempted || latest != first || id != first.id ||
            w != (first.width * 1.5).roundToInt() || h != (first.height * 1.5).roundToInt()) return false
        val command = WindowTransport.resizeCommand(id, w, h) ?: return false
        attempted = true
        latest = null
        accepted = request(command) == "ok"
        return accepted
    }

    private fun restore(first: PanelGeometry): String {
        // Even after a lost acknowledgement the change may take effect. Never replay the
        // enlargement or roll a different task, token or user-adjusted size back.
        var sent = false
        var stable = 0
        repeat(10) { index ->
            Thread.sleep(120)
            snapshot()
            val now = latest
            if (now == null) {
                stable = 0
                return@repeat
            }
            if (now.id != first.id || now.task != first.task || now.uid != first.uid) return "changed"
            if (now.width == first.width && now.height == first.height) {
                val same = abs(now.metresWide - first.metresWide) <= first.metresWide * .005 &&
                    abs(now.metresHigh - first.metresHigh) <= first.metresHigh * .005
                stable = if (same) stable + 1 else 0
                if (stable >= 2 && (sent || index >= 4)) {
                    sample("restored", now)
                    return "verified"
                }
            } else {
                stable = 0
                if (now.width != (first.width * 1.5).roundToInt() ||
                    now.height != (first.height * 1.5).roundToInt()) return "changed"
                if (!sent) {
                    if (!accepted) sample("after", now)
                    val command = WindowTransport.resizeCommand(first.id, first.width, first.height)
                        ?: return "unsafe"
                    sent = true
                    request(command) // Confirmation always comes from fresh observations.
                }
            }
        }
        return "unconfirmed"
    }

    fun check() {
        val parsed = PanelResizeRequest.parse("Make Stremio fifty percent bigger")
        if (parsed?.app != "stremio" || parsed.percent != 50) {
            println("result parser not-needed")
            return
        }
        var stage = "before"
        var cleanup = "not-needed"
        try {
            val result = PanelGeometry.resize(pkg, uid, parsed.percent, read = {
                val filtered = snapshot()
                if (before == null) latest?.let {
                    before = it
                    sample("before", it)
                    stage = "plan"
                }
                filtered
            }, write = ::enlarge, allowed = { true }, pause = { Thread.sleep(120) })
            if (attempted) latest?.takeIf { it.id == before?.id && it.task == before?.task }
                ?.let { sample("after", it) }
            stage = when {
                result.verified && accepted -> "verified"
                accepted -> "verification"
                attempted -> "dispatch"
                else -> stage
            }
        } finally {
            if (attempted) cleanup = restore(requireNotNull(before))
        }
        println("result $stage $cleanup")
    }
}

fun main(args: Array<String>) {
    val uid = args.singleOrNull()?.toIntOrNull() ?: return
    if (uid in 10_000..99_999) PanelCheck(uid).check()
}
