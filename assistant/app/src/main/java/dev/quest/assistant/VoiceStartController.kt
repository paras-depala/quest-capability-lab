package dev.quest.assistant

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import dev.quest.assistant.VoiceStartState.Step

/** Main thread. Only an explicit Start or an active user's background opt-in creates work. */
internal class VoiceStartController(
    private val activity: Activity,
    private val requestCode: Int,
    private val focused: () -> Boolean,
    private val enableLocal: () -> Unit,
    private val report: (String) -> Unit,
    private val changed: () -> Unit
) {
    private companion object {
        val starts = VoiceStartState()
    }

    private val session = AssistantSession
    private var pending: VoiceStartState.Ticket? = null
    var promptOpen = false
        private set

    private fun has(permission: String) =
        activity.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

    fun granted() = has(Manifest.permission.RECORD_AUDIO)

    fun start() {
        if (promptOpen || !focused() || session.busy || !session.voiceEnabled) return
        pending = starts.begin(session.nativePermissionEpoch, session.voiceModeActive)
        sync()
    }

    // Called by Apply while the settings dialog may still have window focus.
    fun enableBackground() {
        if (promptOpen || !session.voiceModeActive || !session.backgroundAllowed) return
        pending = starts.begin(session.nativePermissionEpoch, true, backgroundOnly = true)
        sync()
    }

    fun cancel() {
        starts.cancel()
        pending = null
    }

    fun destroy() {
        starts.cancel(pending)
        pending = null
        promptOpen = false
    }

    fun permissionResult() {
        if (!promptOpen) return
        promptOpen = false
        sync()
        changed()
    }

    private fun denied() {
        if (session.voiceModeActive) session.setVoiceMode(false)
        report("Microphone access is off. You can still type.")
    }

    fun sync() {
        if (promptOpen || activity.isFinishing || activity.isDestroyed) return
        val ticket = pending
        if (ticket == null) {
            // Do not let returning from Settings with the grant revoked leave
            // an armed session that can restart on a subsequent permission change.
            if (session.voiceModeActive && focused() && !granted()) denied()
            return
        }
        val mic = granted()
        val background = session.backgroundAllowed && !BackgroundVoiceService.enabled()
        val notifications = has(Manifest.permission.POST_NOTIFICATIONS)
        val step = starts.advance(ticket, session.nativePermissionEpoch, session.voiceEnabled,
            session.voiceModeActive, focused(), mic, background, notifications)
        if (step == Step.WAIT) return
        if (step == Step.REQUEST) {
            val missing = buildList {
                if (!mic) add(Manifest.permission.RECORD_AUDIO)
                if (background && !notifications) add(Manifest.permission.POST_NOTIFICATIONS)
            }
            promptOpen = true
            changed()
            try {
                activity.requestPermissions(missing.toTypedArray(), requestCode)
            } catch (_: RuntimeException) {
                permissionResult()
            }
            return
        }
        // Session changes synchronously refresh the surfaces. Consume first to
        // prevent a nested refresh from dispatching the same activation again.
        pending = null
        if (step == Step.DISCARD) return
        if (step == Step.DENIED) { denied(); return }
        if (step != Step.ADD_BACKGROUND) {
            if (!session.startRosieSession()) return
            enableLocal()
        }
        if (step != Step.START_LOCAL) BackgroundVoiceService.enable(activity, focused)
        changed()
    }
}
