package dev.quest.assistant

/** A change is never inferred from a reply, a navigation result or a model-provided value. */
internal object QuestControl {
    // Accept only the entire local grammar. The decoded score is diagnostic
    // here and never grants access to a prompt, a player action or an approval.
    fun spoken(value: QuietTranscript?, media: Boolean = false): QuestCommand? {
        if (value == null || value.recoveredTrack != null || value.confidence !in 0f..1f ||
            value.noSpeech !in 0f..(if (media) .35f else .45f)) return null
        val command = QuestCommand.parse(value.text) ?: return null
        if (AbortWords.command(value.text) != null || ApprovalWords.decisionPhrase(value.text)) return null
        return command
    }

    // Ambiguous wording still needs a usable ChatGPT prompt. It can only offer a
    // single preselected settings page, never any of the general device tools.
    fun settingsPrompt(value: QuietTranscript?, media: Boolean): Boolean =
        value != null && value.recoveredTrack == null && value.usableForPrompt() &&
            value.confidence <= 1f && value.noSpeech in 0f..(if (media) .35f else .45f) &&
            QuestSettingsTool.pages(value.text).isNotEmpty()

    fun readOnly(command: QuestCommand): Boolean = when (command) {
        is QuestCommand.Info, is QuestCommand.Help -> true
        is QuestCommand.Brightness -> command.change == LevelChange.Read
        is QuestCommand.Volume -> command.change == LevelChange.Read
        is QuestCommand.Open -> false
    }

    // These five Horizon handlers acknowledged a request but left the previous
    // page visible on Quest. Only a direct system handler can target those pages.
    fun needsAndroidSettings(target: QuestCommand.Open): Boolean = when (target) {
        QuestCommand.Open.SOUND, QuestCommand.Open.ACCESSIBILITY, QuestCommand.Open.BATTERY,
        QuestCommand.Open.APPS, QuestCommand.Open.NOTIFICATIONS -> true
        else -> false
    }

    fun help(action: QuestCommand.Help): String = when (action) {
        QuestCommand.Help.RECENTER -> "Open Quick Controls in Navigator and choose Reset view."
        QuestCommand.Help.PASSTHROUGH -> "In Navigator, open Quick Controls and choose See your surroundings."
        QuestCommand.Help.POWER -> "Use the headset’s power button for the power menu."
        QuestCommand.Help.SEPARATE -> "Ask for one headset change at a time."
        QuestCommand.Help.LEVEL -> "Say a whole percentage, like 40 percent."
    }
}
