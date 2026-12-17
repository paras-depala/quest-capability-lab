package dev.quest.assistant

/** A change is never inferred from a reply, a navigation result or a model-provided value. */
internal object QuestControl {
    fun readOnly(command: QuestCommand): Boolean = when (command) {
        is QuestCommand.Info, is QuestCommand.Help -> true
        is QuestCommand.Brightness -> command.change == LevelChange.Read
        is QuestCommand.Volume -> command.change == LevelChange.Read
        is QuestCommand.Open -> false
    }

    fun help(action: QuestCommand.Help): String = when (action) {
        QuestCommand.Help.RECENTER -> "Open Quick Controls in Navigator and choose Reset view."
        QuestCommand.Help.PASSTHROUGH -> "In Navigator, open Quick Controls and choose See your surroundings."
        QuestCommand.Help.POWER -> "Use the headset’s power button for the power menu."
        QuestCommand.Help.SEPARATE -> "Ask for one headset change at a time."
        QuestCommand.Help.LEVEL -> "Say a whole percentage, like 40 percent."
    }
}
