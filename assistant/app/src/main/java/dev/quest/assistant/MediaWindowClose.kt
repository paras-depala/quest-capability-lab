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
            allowElevated: Boolean, wireless: Boolean, check: () -> Boolean): String {
        val target = CloseTarget.entries.singleOrNull { it.app == app }
            ?: return "I can close only YouTube or Stremio 2D here."
        if (Looper.myLooper() == Looper.getMainLooper()) return "Window control is unavailable."
        return Request(context, target, epoch, token, allowElevated, wireless, check).execute()
    }

    private class Request(val context: Context, val target: CloseTarget, val epoch: Long,
                          val token: AtomicBoolean, val elevated: Boolean, val wireless: Boolean,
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

        private fun deviceAllowed() = elevated && live() && onMain {
            media() && AssistantSession.shellToolsAllowed && AssistantSession.appsPreauthorized
        }

        private fun connectionHelp(snapshot: String?): String = when {
            !AssistantSession.shellToolsAllowed -> "Device control is off in Custom access. $manual"
            !elevated -> "To close $name without a visible X, open Device control and choose Wireless ADB pairing."
            snapshot != null -> "I couldn’t identify one open $name task. $manual"
            wireless -> "Check the Wireless ADB connection in Device control. $manual"
            !runCatching { rikka.shizuku.Shizuku.pingBinder() }.getOrDefault(false) ->
                "The selected device service is offline. You can use Wireless ADB pairing in Device control."
            !runCatching { rikka.shizuku.Shizuku.checkSelfPermission() ==
                android.content.pm.PackageManager.PERMISSION_GRANTED }.getOrDefault(false) ->
                "Allow Quest Assistant in Shizuku’s Authorized applications to close $name."
            else -> "I couldn’t read the Quest window list. Check Device control in Rosie’s menu."
        }

        fun execute(): String {
            var access: MediaCloseAccess? = null
            try {
                if (!live()) return uncertain
                val label = target.app.name.lowercase()
                val owner = apps.panelOwner(label, null)?.takeIf { it.first == target.pkg }
                    ?: return "I couldn’t identify an eligible $name app."
                val initial = onMain {
                    val service = if (media()) MediaNavigation.closeService() else null
                    if (MediaNavigation.available() && service == null) return@onMain null
                    val active = service?.activePlaybackTarget()?.takeIf { it.packageName == target.pkg }
                    service?.let { MediaCloseAccess(it, target) } to active
                } ?: return "Another task is using media controls."
                val shell = if (elevated && !wireless) PanelShell(context, token) else null
                val detail = shell.use {
                    fun read() = if (!deviceAllowed()) null else if (wireless)
                        LocalWirelessAdb.panelSnapshot(epoch, token) else shell?.snapshot()
                    val snapshot = read()
                    val before = PlayerTask.find(snapshot, target, owner.second)
                    if (!live()) return uncertain

                    // Prefer the window's own control. Give Android time to publish the
                    // interactive windows and never toggle the flag between reads.
                    val windows = initial.first
                    access = windows
                    val first = windows?.let {
                        onMain { if (media()) it.open() }
                        Thread.sleep(120L)
                        observe(it) ?: run { Thread.sleep(120L); observe(it) }
                    }
                    if (!live()) return uncertain
                    if (windows != null && first?.actionable == true && first.panel != null) {
                        val accepted = onMain { media() && windows.dispatch(first, ::media) }
                        if (!accepted) return "$uncertain $manual"
                        if (before != null) {
                            val outcome = PlayerClose.verify(before, ::deviceAllowed, ::read) { Thread.sleep(200L) }
                            return receipt(outcome)
                        }
                        var absent = false
                        repeat(5) {
                            if (!live()) return uncertain
                            Thread.sleep(220L)
                            val gone = observe(windows, true)?.gone(first.panel) == true
                            if (gone && absent && live()) return "I can no longer see the $name window. Closure is unconfirmed."
                            absent = gone
                        }
                        return "$uncertain $manual"
                    }

                    // Only the direct local close grammar can request this. The user's
                    // existing app, media, device and Android grants must all still be
                    // current. No generic force-stop privilege is granted or used.
                    if (before != null) {
                        fun revalidate(): Boolean = deviceAllowed() &&
                            apps.panelOwner(label, null) == owner && deviceAllowed()
                        val outcome = PlayerClose.stop(before, ::deviceAllowed, ::read, { task ->
                            if (!revalidate()) false
                            else if (wireless) LocalWirelessAdb.stopPlayer(epoch, token, task, ::revalidate)
                            else shell?.stopPlayer(task) == true
                        }) { Thread.sleep(200L) }
                        return receipt(outcome)
                    }
                    connectionHelp(snapshot)
                }
                val active = initial.second
                if (active != null && live() && pause(active)) return "$name paused. $detail"
                return detail
            } catch (_: Exception) {
                return "$uncertain $manual"
            } finally {
                ended.set(true)
                access?.let { windows ->
                    // Do not leave inventory access enabled on timeout or cancellation.
                    main.post { runCatching { windows.restore() } }
                }
            }
        }

        private fun receipt(result: PlayerClose.Result): String {
            android.util.Log.i("QuestMediaClose", "result=" + result.name + " target=" + target.name)
            return when (result) {
                PlayerClose.Result.CLOSED -> "The $name window closed."
                PlayerClose.Result.CHANGED -> "The $name window changed. I stopped."
                PlayerClose.Result.INTERRUPTED -> "Device control ended. $uncertain"
                PlayerClose.Result.UNCONFIRMED -> "$uncertain $manual"
            }
        }

        private fun observe(access: MediaCloseAccess, verify: Boolean = false): MediaCloseAccess.Frame? = onMain {
            if (!media()) null else runCatching { access.observe(verify) }.getOrNull()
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
