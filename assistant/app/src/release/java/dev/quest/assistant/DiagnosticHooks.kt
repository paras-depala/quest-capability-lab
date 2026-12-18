@file:Suppress("UNUSED_PARAMETER")

package dev.quest.assistant

import android.view.View

// The matching debug implementations run headset checks. The daily build has
// no matching command strings, callbacks, file handshake or input simulation.
internal object RoomPanelCheck {
    val REQUEST: String? = null
    fun arm(panel: PanelActivity) = false
    fun cancel() = Unit
    fun pending() = false
    fun run(root: View, ready: () -> Boolean) = Unit
}

internal object QuestRouteCheck {
    val REQUEST: String? = null
    fun stop() = Unit
    fun start(panel: PanelActivity, scope: () -> Boolean) = Unit
}
