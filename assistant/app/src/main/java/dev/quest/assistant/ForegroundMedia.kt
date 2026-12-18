package dev.quest.assistant

/** Foreground media exceptions are local. A rejected candidate cannot fall
 * through to the composer, a model, a menu click or another player. */
internal object ForegroundMedia {
    sealed interface Decision
    object Ordinary : Decision
    object Ignore : Decision
    object Status : Decision
    object PauseAfterResume : Decision
    data class Local(val step: MediaConversation.Step) : Decision

    fun decide(value: QuietTranscript?, echo: Boolean, nearby: Boolean,
               players: ContinuousVoice.TurnPlayers?, current: PlaybackTarget?,
               authorized: Boolean, resuming: Boolean, paused: PlaybackTarget?,
               stillPaused: () -> Boolean, answer: (String) -> PlayerCommand?,
               follow: (String) -> Boolean): Decision {
        if (AbortWords.recognized(value) != null) return Ordinary
        if (echo || value == null || players?.stale(value, current) { answer(it) != null } == true)
            return Ignore
        val armed = players?.target
        val bound = authorized && armed != null && armed == current
        val text = ContinuousVoice.clean(value.text)
        // Let the shared router validate local actions and explain any failure.
        // A weak player parser or pending track answer must never consume them.
        if (!resuming && value.recoveredTrack == null && (RoutineControls.mediaAction(value.text) ||
            authorized && armed == current && PlayerWindowRequest.listChoice(value.text, current) != null)) return Ordinary
        val clarification = answer(text)
        val weak = ContinuousVoice.localPlayer(value)
        val scoped = if (weak != null && bound) ForegroundTurns.player(value, armed, current) { clarification } else null
        value.recoveredTrack?.let {
            return if (!resuming && bound && value.confidence in .80f..1f && value.noSpeech in 0f..0.35f &&
                ContinuousVoice.recoveryInScope(value, armed, current, clarification))
                Local(it) else Ignore
        }

        // While Android verifies Resume, only an explicit opposite action may wait.
        if (resuming) {
            val pause = scoped == MediaConversation.Control(PlaybackControl.PAUSE) ||
                value.usableForControl() && value.confidence <= 1f && value.noSpeech in 0f..0.35f &&
                    MediaConversation.control(value.text) == PlaybackControl.PAUSE
            return if (bound && pause) PauseAfterResume else Ignore
        }
        if (paused != null && ContinuousVoice.resumeWords(value)) {
            return if (bound && clarification == null && stillPaused() &&
                (ContinuousVoice.resumeMatch(value) || scoped == MediaConversation.Control(PlaybackControl.RESUME)))
                Local(MediaConversation.Control(PlaybackControl.RESUME)) else Ignore
        }
        if (weak != null) return scoped?.let { Local(it) } ?: Ignore
        if (value.recoveredTrack == null && (PanelRoute.spoken(value.text) != null ||
            VoiceUiWords.natural(value.text, false)?.let(RoutineControls::local) == true)) return Ordinary
        // Even without audible media a low-scoring player phrase must not
        // be reinterpreted as a prompt and reparsed by the foreground tools.
        if (!value.usableForControl() && (clarification != null || MediaConversation.control(text) != null ||
                PlayerWords.parse(text) != null)) return Ignore
        if (nearby && ContinuousVoice.statusRequest(value) && QuestCommand.parse(value.text) == null)
            return Status
        val subtitles = bound && MediaRules.normalized(value.text) == "subtitles" &&
            ContinuousVoice.localScope(armed, current, clarification)
        if (nearby && !ContinuousVoice.accept(value, true, clarification != null || follow(text), "", subtitles))
            return Ignore
        return Ordinary
    }
}
