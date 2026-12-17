package dev.quest.assistant

import android.content.pm.ApplicationInfo
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import java.io.File

/** Fixed debug job for the authorised PC. No microphone, exported endpoint or variable action. */
internal object QuestRouteCheck {
    const val REQUEST = "/check-wifi-sound"
    private val ui = Handler(Looper.getMainLooper())
    private var pending: Runnable? = null

    fun stop() {
        pending?.let { ui.removeCallbacks(it) }
        pending = null
    }

    fun start(panel: PanelActivity, scope: () -> Boolean) {
        val session = AssistantSession
        val epoch = session.nativePermissionEpoch
        val thread = session.activeThreadId()
        val operation = session.operationToken()
        val power = panel.getSystemService(PowerManager::class.java)
        fun permitted() = !panel.isFinishing && !panel.isDestroyed && power?.isInteractive == true &&
            !session.busy && !session.voiceModeActive && !BackgroundVoiceService.enabled() &&
            session.mediaPreauthorized && session.installedAppsAllowed && !session.nativeConfirmEach &&
            session.nativePermissionEpoch == epoch && session.activeThreadId() == thread &&
            session.operationToken() == operation && !ContinuousChecks.active() && scope()

        stop()
        if (panel.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE == 0 ||
            !panel.hasWindowFocus() || !permitted()) return
        val marker = File(panel.cacheDir, "quest-wifi-sound.ready")
        // The host signals only after matching the Wi-Fi heading and stable system focus.
        // A late signal from an expired job must never trigger the next one.
        if (marker.exists() && !marker.delete()) return
        val wifi = QuestCommand.parse("Open Wi-Fi settings")
        val sound = QuestCommand.parse("Open sounds settings")
        if (wifi != QuestCommand.Open.WIFI || sound != QuestCommand.Open.SOUND) return
        val before = session.replySerial
        session.runQuestCommand(wifi, panel) { panel.hasWindowFocus() && permitted() }
        val serial = session.replySerial
        if (before == serial || session.lastReply != "Requested Wi-Fi settings.") return
        val deadline = SystemClock.elapsedRealtime() + 25_000L
        fun valid() = permitted() && session.replySerial == serial && SystemClock.elapsedRealtime() < deadline
        val wait = object : Runnable {
            override fun run() {
                if (pending !== this) return
                if (!valid()) return stop()
                if (!marker.isFile || !MediaNavigation.available()) {
                    ui.postDelayed(this, 250L)
                    return
                }
                stop()
                if (panel.hasWindowFocus() || marker.length() != 0L || !marker.delete()) return
                session.runQuestCommand(sound) { !panel.hasWindowFocus() && valid() }
            }
        }
        pending = wait
        ui.postDelayed(wait, 250L)
    }
}
