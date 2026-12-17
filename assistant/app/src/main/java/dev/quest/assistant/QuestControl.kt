package dev.quest.assistant

/** A change is never inferred from a reply, a navigation result or a model-provided value. */
internal object QuestControl {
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
