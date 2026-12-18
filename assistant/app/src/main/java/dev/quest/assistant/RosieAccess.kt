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
    val remember: Boolean = true,
    val skipAds: Boolean = true,
    val closeApps: Boolean = true,
    val vision: Boolean = true,
    val motion: Boolean = true
) {
    val backgroundAllowed get() = voice && background
    val appsAllowed get() = nativeTools && appTools
    val mediaAllowed get() = appsAllowed && media
    val shellAllowed get() = appsAllowed && shellTools
    val autoSkipAllowed get() = mediaAllowed && skipAds
    val closeAllowed get() = appsAllowed && closeApps
    val motionAllowed get() = room && motion
    val approval get() = "optional"

    // Stop listening is a pause. Only an explicit start may resume the recorder.
    fun panelDefaults(policy: String?, busy: Boolean) =
        copy(voice = false).takeIf { policy == null && !busy }

    fun start(busy: Boolean) = takeIf { !busy && voice }

    fun whileEditing(listening: Boolean) = copy(voice = listening && voice)

    fun ended() = copy(voice = false, room = false, shellTools = false)

    fun shouldSpeak(listening: Boolean) = if (listening) voiceReplies else speak

    // A force-stop can discard edits. Its optional pre-approval is never saved.
    fun maySkipCloseApproval(explicit: Boolean) = explicit && shellAllowed && closeAllowed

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
        "ordinary_history" to remember,
        "ordinary_skip_ads" to skipAds,
        "ordinary_close_apps" to closeApps,
        "ordinary_vision" to vision,
        "ordinary_motion" to motion
    )

    companion object {
        fun restore(saved: Map<String, *>): RosieAccess {
            // Prior versions also wrote ordinary_voice_navigation=false on Stop.
            // ordinary_mic carries the actual custom choice. ordinary_speak only
            // controlled replies with the mic off. Neither changes the other.
            // The retired confirmation switches selected a prompt style, not
            // a capability. Restore only the individual capability choices.
            fun enabled(key: String) = key !in saved || saved[key] == true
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
                remember = enabled("ordinary_history"),
                skipAds = enabled("ordinary_skip_ads"),
                closeApps = enabled("ordinary_close_apps"),
                vision = enabled("ordinary_vision"),
                motion = enabled("ordinary_motion")
            )
        }
    }
}
