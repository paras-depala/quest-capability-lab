package dev.quest.assistant

import android.content.Intent
import android.os.SystemClock
import java.util.UUID

/** The exported panel never accepts a destination or text from an Intent. */
internal object RoomPanelHandoff {
    private const val EXTRA = "dev.quest.assistant.ROOM_TICKET"
    private val pending = PendingPanelRoute()
    private fun scope() = with(AssistantSession) {
        PanelScope(nativePermissionEpoch, operationToken(), account?.id, activeThreadId(),
            mode, voiceModeActive, replySerial)
    }

    fun open(room: RoomActivity, route: PanelRoute): Boolean {
        val id = UUID.randomUUID().toString()
        pending.issue(id, route, scope(), SystemClock.elapsedRealtime())
        return try {
            room.startActivity(Intent(room, PanelActivity::class.java)
                .setAction(PanelActivity.FROM_ROOM).putExtra(EXTRA, id)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP))
            true
        } catch (_: Exception) {
            pending.cancel(id)
            false
        }
    }

    fun claim(intent: Intent): String? {
        if (intent.action != PanelActivity.FROM_ROOM) return null
        val id = runCatching { intent.getStringExtra(EXTRA) }.getOrNull() ?: return null
        return id.takeIf { pending.claim(it, scope(), SystemClock.elapsedRealtime()) }
    }

    fun take(id: String) = pending.take(id, scope(), SystemClock.elapsedRealtime())
    fun cancel(id: String? = null) = pending.cancel(id)
}
