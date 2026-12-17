package dev.quest.assistant

/** The same prompts as the USB jobs, through the real gates with a player present.
 * These are supplied transcripts. No Android calls, input events or microphone. */
internal fun questScenarios() {
    val routes = listOf(
        "Open Quest settings", "Open Wi-Fi settings", "Open Bluetooth settings",
        "Open display settings", "Open sound settings", "Open storage settings",
        "Open accessibility settings", "Open battery settings", "Open app settings",
        "Open notification settings", "Open hand tracking settings", "Open Files",
        "Open Downloads", "Open media files", "Bring Rosie back"
    )
    check(routes.size == QuestCommand.Open.entries.size)
    val phrases = routes.zip(QuestCommand.Open.entries).toMap<String, QuestCommand>() + mapOf(
        "Battery level" to QuestCommand.Info.BATTERY,
        "Is it charging" to QuestCommand.Info.CHARGING,
        "How much space is left" to QuestCommand.Info.STORAGE,
        "Am I online" to QuestCommand.Info.INTERNET,
        "Is WiFi on" to QuestCommand.Info.WIFI,
        "Where is my audio going" to QuestCommand.Info.AUDIO,
        "Quest status" to QuestCommand.Info.SUMMARY,
        "What is my brightness" to QuestCommand.Brightness(LevelChange.Read),
        "Set brightness to 36 percent" to QuestCommand.Brightness(LevelChange.Set(36)),
        "Dim the screen" to QuestCommand.Brightness(LevelChange.Adjust(null, false)),
        "Make it brighter" to QuestCommand.Brightness(LevelChange.Adjust(null, true)),
        "How loud is it" to QuestCommand.Volume(LevelChange.Read),
        "Volume down" to QuestCommand.Volume(LevelChange.Adjust(null, false)),
        "Volume up" to QuestCommand.Volume(LevelChange.Adjust(null, true)),
        "Set volume to 60 percent" to QuestCommand.Volume(LevelChange.Set(60)),
        "Set volume to 67 percent" to QuestCommand.Volume(LevelChange.Set(67)),
        "Mute the sound" to QuestCommand.Volume(LevelChange.Mute(true)),
        "Unmute" to QuestCommand.Volume(LevelChange.Mute(false)),
        "Recenter my view" to QuestCommand.Help.RECENTER,
        "Turn on passthrough" to QuestCommand.Help.PASSTHROUGH,
        "Restart the Quest" to QuestCommand.Help.POWER
    )
    for ((phrase, expected) in phrases) scenario("headset command $phrase") {
        val v = QuietTranscript(phrase, .97f, .01f)
        check(QuestCommand.parse(phrase) == expected)
        check(VoiceTurnRouter.route(v, false, false, true) == VoiceTurn.Prompt(phrase))
        check(VoiceTurnRouter.route(v, false, true, true) is VoiceTurn.Ignored)
        val window = BackgroundVoiceWindow(0L, continuous = true)
        check(window.accept(v, 50L, true) == null)
        val special = window.accept(v, 50L, false)
        if (expected == QuestCommand.Info.BATTERY) {
            check(special == BackgroundVoiceWindow.Command.STATUS)
        } else {
            check(special == null)
            check(ContinuousVoice.accept(v, true, false, "", true))
            check(QuestCommand.parse(ContinuousVoice.clean(phrase)) == expected)
        }
        check(!ContinuousVoice.accept(v, true, false, phrase, true))
        if (!QuestControl.readOnly(expected)) {
            val weak = v.copy(confidence = .55f)
            check(!ContinuousVoice.accept(weak, true, false, "", true))
            check(ContinuousVoice.localPlayer(weak) == null)
        }
        check(effects.isEmpty())
    }
}
