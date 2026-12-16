package dev.quest.assistant

internal class BackgroundVoiceWindow(startedAt: Long, private val continuous: Boolean = false) {
    enum class Command { WAKE, SLEEP, STOP, OFF, STATUS, CHAT, WORK, PAUSE, RESUME, NEXT_EPISODE }

    private val deadline = startedAt + 30 * 60_000L
    private var awakeUntil = if (continuous) Long.MAX_VALUE else 0L

    fun expired(now: Long) = !continuous && now >= deadline
    fun awake(now: Long) = now < awakeUntil && !expired(now)
    fun sleep() { awakeUntil = 0L }

    fun accept(value: QuietTranscript?, now: Long, interruptOnly: Boolean): Command? {
        if (expired(now)) return null
        when (AbortWords.recognized(value)?.verb) {
            "stop" -> { if (!continuous) sleep(); return Command.STOP }
            "mute" -> { sleep(); return Command.OFF }
        }
        if(continuous&&!interruptOnly&&awake(now)&&value?.usableForPrompt()==true&&
            value.confidence>=.55f&&value.noSpeech<=.55f&&
            MediaRules.normalized(ContinuousVoice.clean(value.text)) in setOf("status","status status","battery level","what s my battery level","battery status"))
            return Command.STATUS
        if (interruptOnly || value?.usableForControl() != true) return null
        val words = VoiceUiWords.key(value.text)
        if (words in setOf("hey assistant", "hey quest assistant", "wake up assistant")) {
            awakeUntil = if (continuous) Long.MAX_VALUE else now + 45_000L
            return Command.WAKE
        }
        if (!awake(now)) return null
        val playback = MediaConversation.control(value.text)
        val command = when (words) {
            "go to sleep", "sleep", "assistant sleep" -> Command.SLEEP
            "status", "assistant status", "battery", "battery level" -> Command.STATUS
            "switch to chat", "switch to chat avatar" -> Command.CHAT
            "switch to work", "switch to work avatar" -> Command.WORK
            else -> if (StremioEpisodeRules.nextCommand(words)) Command.NEXT_EPISODE else when (playback) {
                PlaybackControl.PAUSE -> Command.PAUSE
                PlaybackControl.RESUME -> Command.RESUME
                null -> return null
            }
        }
        if (command == Command.SLEEP) sleep() else if (!continuous) awakeUntil = now + 45_000L
        return command
    }
}
