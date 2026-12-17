package dev.quest.assistant

/** In-memory defaults only. Android permissions and account consent are checked separately. */
internal class RosieAccess private constructor(
    val approval: String = "optional",
    val nativeTools: Boolean = true,
    val appTools: Boolean = true,
    val confirmNative: Boolean = false,
    val voice: Boolean = false,
    val room: Boolean = false,
    val shellTools: Boolean = false,
    val allowAllActions: Boolean = false
) {
    enum class Start { BUSY, RESUME_CUSTOM, NEW_SESSION }

    companion object {
        val typed = RosieAccess()
        val started = RosieAccess(voice = true, room = true, shellTools = true, allowAllActions = true)

        // A configured session can also be a manual restriction or an account revocation.
        fun panelDefaults(policy: String?, busy: Boolean): RosieAccess? =
            typed.takeIf { policy == null && !busy }

        fun start(busy: Boolean, customAccess: Boolean): Start = when {
            busy -> Start.BUSY
            customAccess -> Start.RESUME_CUSTOM
            else -> Start.NEW_SESSION
        }

        fun accountChange(confirmRequests: Boolean, nativeTools: Boolean, appTools: Boolean) =
            RosieAccess(
                approval = if (confirmRequests) "always" else "optional",
                nativeTools = nativeTools, appTools = nativeTools && appTools, confirmNative = true
            )
    }
}
