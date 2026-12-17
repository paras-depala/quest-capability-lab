package dev.quest.assistant

import android.content.pm.ApplicationInfo
import android.os.SystemClock
import android.util.Log
import android.view.View
import android.widget.Button
import android.widget.EditText

/** Debug-only typed check. Exercises actual scene buttons, never a simulated controller ray. */
internal object RoomPanelCheck {
    const val REQUEST = "/check-room-avatars"
    private data class Attempt(val epoch: Long, val operation: Long, val deadline: Long, val initial: String)
    private var attempt: Attempt? = null
    private val session get() = AssistantSession

    private fun idle() = !session.busy && !session.voiceModeActive && !BackgroundVoiceService.enabled() &&
        !session.requireReview && session.policy == "optional" && session.movement == "Stationary"

    fun arm(panel: PanelActivity): Boolean {
        if (panel.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE == 0 ||
            !panel.hasWindowFocus() || !idle()) return false
        attempt = Attempt(session.nativePermissionEpoch, session.operationToken(),
            SystemClock.elapsedRealtime() + 25000L, session.mode)
        Log.i("QuestRoom", "check=armed")
        return true
    }

    fun cancel() { attempt = null }
    fun pending() = attempt != null

    fun run(root: View, ready: () -> Boolean) {
        val check = attempt ?: return
        attempt = null
        if (!ready() || !idle() || check.initial != session.mode ||
            session.nativePermissionEpoch != check.epoch || session.operationToken() != check.operation ||
            SystemClock.elapsedRealtime() >= check.deadline ||
            root.findViewById<EditText>(R.id.room_prompt).text.isNotEmpty()) {
            Log.i("QuestRoom", "check=scope_changed")
            return
        }
        val chat = root.findViewById<Button>(R.id.room_chat)
        val work = root.findViewById<Button>(R.id.room_work)
        val current = if (check.initial == "Chat") chat else work
        val other = if (current === chat) work else chat
        // Stay on the main thread. No asynchronous work can overwrite a later user pick.
        val ok = try {
            listOf(current, other, current).all { button ->
                ready() && button.isShown && button.performClick() &&
                    root.findViewById<View>(R.id.room_conversation).isShown &&
                    chat.isSelected != work.isSelected && button.isSelected &&
                    session.mode == (if (button === chat) "Chat" else "Work")
            }
        } finally {
            if (session.mode != check.initial) session.selectMode(check.initial)
        }
        Log.i("QuestRoom", if (ok) "check=tabs_verified" else "check=tabs_unconfirmed")
    }
}
