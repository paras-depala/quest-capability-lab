package dev.quest.assistant

/** User choices, never an Android, Meta, account, or device-pairing grant. */
internal data class RosieAccess(
    val voice: Boolean = true,
    val background: Boolean = true,
    val voiceReplies: Boolean = true,
    val speak: Boolean = true,
    val voiceApproval: Boolean = true,
    val nativeTools: Boolean = true,
    val appTools: Boolean = true,
    val media: Boolean = true,
    val room: Boolean = true,
    val shellTools: Boolean = true,
    val confirmNative: Boolean = false,
    val confirmRequests: Boolean = false,
    val remember: Boolean = true
) {
    val backgroundAllowed get() = voice && background
    val appsAllowed get() = nativeTools && appTools
    val mediaAllowed get() = appsAllowed && media
    val shellAllowed get() = appsAllowed && shellTools
    val approval get() = if (confirmRequests) "always" else "optional"

    // Stop listening is a pause. Only an explicit start may resume the recorder.
    fun panelDefaults(policy: String?, busy: Boolean) =
        copy(voice = false).takeIf { policy == null && !busy }

    fun start(busy: Boolean) = takeIf { !busy && voice }

    fun whileEditing(listening: Boolean) = copy(voice = listening && voice)

    fun ended(accountChange: Boolean = false) = copy(
        voice = false, room = false, shellTools = false,
        confirmNative = accountChange || confirmNative
    )

    fun shouldSpeak(listening: Boolean) = if (listening) voiceReplies else speak

    // A force-stop can discard edits. Its optional pre-approval is never saved.
    fun maySkipCloseApproval(explicit: Boolean) =
        explicit && shellAllowed && !confirmNative && !confirmRequests

    fun preferences() = mapOf(
        "ordinary_mic" to voice,
        "ordinary_background" to background,
        "ordinary_voice_replies" to voiceReplies,
        "ordinary_speak" to speak,
        "ordinary_voice_approval" to voiceApproval,
        "ordinary_native" to nativeTools,
        "ordinary_apps" to appTools,
        "ordinary_media" to media,
        "ordinary_room" to room,
        "ordinary_shell" to shellTools,
        "ordinary_confirm_native" to confirmNative,
        "ordinary_confirm_requests" to confirmRequests,
        "ordinary_history" to remember
    )

    companion object {
        fun restore(saved: Map<String, *>): RosieAccess {
            // Prior versions also wrote ordinary_voice_navigation=false on Stop.
            // ordinary_mic carries the actual custom choice. ordinary_speak only
            // controlled replies with the mic off. Neither changes the other.
            fun enabled(key: String, default: Boolean = true) =
                if (key in saved) saved[key] == true else default
            return RosieAccess(
                voice = enabled("ordinary_mic"),
                background = enabled("ordinary_background"),
                voiceReplies = enabled("ordinary_voice_replies"),
                speak = enabled("ordinary_speak"),
                voiceApproval = enabled("ordinary_voice_approval"),
                nativeTools = enabled("ordinary_native"),
                appTools = enabled("ordinary_apps"),
                media = enabled("ordinary_media"),
                room = enabled("ordinary_room"),
                shellTools = enabled("ordinary_shell"),
                confirmNative = enabled("ordinary_confirm_native", false),
                confirmRequests = enabled("ordinary_confirm_requests", false),
                remember = enabled("ordinary_history")
            )
        }
    }
}
