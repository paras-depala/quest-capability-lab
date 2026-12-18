package dev.quest.assistant

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import java.util.concurrent.CompletableFuture
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/** Runs on the device-task worker. The caller owns the live session and operation.
 * A dispatched close never cascades into another write, even on an ambiguous result. */
internal object MediaWindowClose {
    fun run(context: Context, app: MediaApp, epoch: Long, token: AtomicBoolean,
            allowElevated: Boolean, allowForceStop: Boolean, check: () -> Boolean): String {
        val target = CloseTarget.entries.singleOrNull { it.app == app }
            ?: return "I can close only YouTube or Stremio 2D here."
        if (Looper.myLooper() == Looper.getMainLooper()) return "Window control is unavailable."
        return Request(context, target, epoch, token, allowElevated, allowForceStop, check).execute()
    }

    private class Request(val context: Context, val target: CloseTarget, val epoch: Long,
                          val token: AtomicBoolean, val elevated: Boolean, val forceStop: Boolean,
                          val check: () -> Boolean) {
        private val main = Handler(Looper.getMainLooper())
        private val apps = InstalledApps(context)
        private val name = target.title
        private val manual = "Use the X on the $name window."
        private val uncertain = "I couldn’t verify that $name closed."
        private val deadline = SystemClock.elapsedRealtime() + 11_500L
        private val ended = AtomicBoolean()
        private fun live() = !ended.get() && !token.get() && epoch == AssistantSession.nativePermissionEpoch &&
            SystemClock.elapsedRealtime() < deadline && check()
        private fun media() = live() && AssistantSession.mediaPreauthorized
        private fun <T> onMain(block: () -> T): T {
            val job = FutureTask<T> { block() }
            kotlin.check(main.post(job))
            return try { job.get(2500L, TimeUnit.MILLISECONDS) }
            finally { job.cancel(false) }
        }

        fun execute(): String {
            return try {
                if (!live()) return uncertain
                val owner = apps.panelOwner(target.app.name.lowercase(), null)?.takeIf { it.first == target.pkg }
                    ?: return "I couldn’t identify an eligible $name app."
                val initial = onMain {
                    val service = if (media()) MediaNavigation.closeService() else null
                    if (MediaNavigation.available() && service == null) return@onMain null
                    val active = service?.activePlaybackTarget()?.takeIf { it.packageName == target.pkg }
                    service?.let { MediaCloseAccess(it, target) } to active
                } ?: return "Another task is using media controls."
                val access = initial.first
                val first = access?.let { observe(it) }
                if (!live()) return uncertain
                if (first != null && !first.complete && first.panel == null)
                    return "I couldn’t identify one $name window. $manual"
                val wireless = elevated && LocalWirelessAdb.ready(epoch)
                val shell = if (elevated && !wireless) PanelShell(context, token) else null
                shell.use {
                    fun read(): String? {
                        if (!elevated || !live()) return null
                        return if (wireless) LocalWirelessAdb.panelSnapshot(epoch, token) else shell?.snapshot()
                    }
                    val before = if (first?.control != null || target.canStop(elevated, forceStop))
                        read()?.let { PanelGeometry.find(it, target.pkg, owner.second) } else null
                    if (!live()) return uncertain
                    if (access != null && first?.control != null && first.panel != null && first.complete) {
                        val accepted = onMain {
                            if (!media()) false else try {
                                access.open()
                                access.dispatch(first, ::media)
                            } finally { access.restore() }
                        }
                        if (!accepted) return "$uncertain $manual"
                        if (before != null && verifySpatial(before, ::read)) return "The $name window closed."
                        var absent = false
                        repeat(5) {
                            if (!live()) return uncertain
                            Thread.sleep(220L)
                            val gone = observe(access, true)?.gone(first.panel) == true
                            if (gone && absent && live()) return "I can no longer see the $name window. Closure is unconfirmed."
                            absent = gone
                        }
                        return "$uncertain $manual"
                    }

                    // Only Stremio 2D, a fresh unique visible panel and the existing
                    // destructive-action preapproval. Never force-stop Google apps.
                    if (before != null && target.canStop(elevated, forceStop) && (access == null || first?.complete == true)) {
                        fun samePanel(): Boolean {
                            if (!live()) return false
                            val launcher = apps.mediaLauncher(MediaApp.STREMIO, true).target ?: return false
                            if (launcher.packageName != target.pkg || !apps.forceStopEligible(launcher) ||
                                apps.panelOwner("stremio", null) != owner) return false
                            if (read()?.let { PanelGeometry.find(it, target.pkg, owner.second) } != before) return false
                            return onMain { live() && AssistantSession.shellToolsAllowed &&
                                AssistantSession.allActionsPreauthorized && AssistantSession.appsPreauthorized }
                        }
                        val accepted = if (wireless)
                            samePanel() && LocalWirelessAdb.forceStop(target.pkg, epoch, token).successful
                        else PanelShell.stopStremio(context, token, ::samePanel)
                        if (!accepted) return "$uncertain $manual"
                        if (verifySpatial(before, ::read)) return "The $name window closed."
                        return "Android accepted the $name force-stop. Window closure is unconfirmed."
                    }
                }
                val active = initial.second
                if (active != null && live() && (first == null || first.panel?.window == active.windowId) &&
                    pause(active)) return "$name paused. $manual"
                "I couldn’t find a safe close control for $name. $manual"
            } catch (_: Exception) {
                "$uncertain $manual"
            } finally { ended.set(true) }
        }

        private fun observe(access: MediaCloseAccess, verify: Boolean = false): MediaCloseAccess.Frame? = onMain {
            if (!media()) null else try {
                access.open()
                access.observe(verify)
            } finally { access.restore() }
        }

        private fun verifySpatial(before: PanelGeometry, read: () -> String?): Boolean {
            var absent = false
            repeat(4) {
                if (!live()) return false
                Thread.sleep(180L)
                val gone = target.gone(before, read())
                if (absent && gone && live()) return true
                absent = gone
            }
            return false
        }

        // No generic Back or Home action. Only the already-bound active player
        // can be paused, and a pause receipt never counts as a closed window.
        private fun pause(active: PlaybackTarget): Boolean {
            val receipt = CompletableFuture<MediaOutcome>()
            val started = onMain {
                fun allowed() = media() && !receipt.isDone && MediaNavigation.playbackTarget() == active
                if (!allowed() || MediaNavigation.closeService() == null) false
                else if (target == CloseTarget.STREMIO)
                    MediaNavigation.player(PlayerCommand(PlayerOp.PAUSE), active, ::allowed, null, false, null) {
                        receipt.complete(it)
                    }
                else MediaNavigation.playback(PlaybackControl.PAUSE, active, ::allowed) { receipt.complete(it) }
            }
            if (!started) return false
            return try {
                val remaining = (deadline - SystemClock.elapsedRealtime()).coerceIn(1L, 6900L)
                receipt.get(remaining, TimeUnit.MILLISECONDS).evidence == MediaEvidence.PAUSED && live()
            } finally { receipt.cancel(false) }
        }
    }
}
