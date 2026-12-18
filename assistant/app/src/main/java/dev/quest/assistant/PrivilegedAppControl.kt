package dev.quest.assistant

import android.os.Handler
import android.os.Looper
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/** Foreground gate for the restricted Wireless ADB force-stop operation.
 * Pairing belongs to the session, so switching surfaces only cancels local work. */
internal class PrivilegedAppControl(private val permitted: () -> Boolean) {
    private val ui = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()
    private var active = false
    private var closed = false
    private var pending: AtomicBoolean? = null

    fun onResume() { active = !closed }
    fun onPause() {
        active = false
        disconnect()
    }
    fun disconnect() {
        pending?.set(true)
        pending = null
    }
    fun destroy() {
        closed = true
        onPause()
        worker.shutdown()
    }

    fun ready() = active && permitted() && LocalWirelessAdb.ready(AssistantSession.nativePermissionEpoch)
    fun backend() = if (ready()) "wireless_adb" else "none"
    fun status(): String {
        val epoch = AssistantSession.nativePermissionEpoch
        return when {
            LocalWirelessAdb.ready(epoch) -> "Wireless ADB is ready. Verified the local shell."
            LocalWirelessAdb.paired(epoch) -> "Wireless ADB is paired. Open Wireless ADB pairing and enter the connection port."
            else -> "Open Wireless ADB pairing to connect device control."
        }
    }

    fun forceStop(target: String, cancelled: AtomicBoolean, complete: (ActionResult) -> Unit) {
        if (!ready() || pending != null) {
            complete(ActionResult("unavailable", "Wireless ADB or foreground control is unavailable."))
            return
        }
        if (!ShellAppPolicy.allowedName(target) || cancelled.get()) {
            complete(ActionResult("rejected", "Invalid or cancelled target."))
            return
        }
        val epoch = AssistantSession.nativePermissionEpoch
        pending = cancelled
        worker.execute {
            val result = if (cancelled.get() || !LocalWirelessAdb.ready(epoch))
                ActionResult("cancelled", "Wireless authorization ended.")
            else LocalWirelessAdb.forceStop(target, epoch, cancelled)
            ui.post {
                if (pending === cancelled) pending = null
                complete(result)
            }
        }
    }
}
