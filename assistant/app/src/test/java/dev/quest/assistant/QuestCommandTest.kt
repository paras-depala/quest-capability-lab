package dev.quest.assistant

import dev.quest.assistant.QuestCommand.Brightness
import dev.quest.assistant.QuestCommand.Help
import dev.quest.assistant.QuestCommand.Info
import dev.quest.assistant.QuestCommand.Open
import dev.quest.assistant.QuestCommand.Volume
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class QuestCommandTest {
    private fun expect(command: QuestCommand, vararg phrases: String) =
        phrases.forEach { assertEquals(it, command, QuestCommand.parse(it)) }
    private fun reject(vararg phrases: String) =
        phrases.forEach { assertNull(it, QuestCommand.parse(it)) }

    @Test fun information() {
        expect(Info.BATTERY, "How much battery is left?", "What percentage is my battery?",
            "How much battery do I have left?", "Check my headset battery", "Battery level")
        expect(Info.CHARGING, "Is it charging?", "Is my Quest currently charging?")
        expect(Info.STORAGE, "How much space is left?", "How much space do I have?",
            "How much free storage do I have left?", "Show available storage")
        expect(Info.INTERNET, "Am I online?", "Check my internet connection", "Is my internet working?")
        expect(Info.WIFI, "Is Wi-Fi on?", "Are we connected to Wi Fi?", "Check my Wi‑Fi status")
        expect(Info.AUDIO, "Where is my audio going?", "Are my headphones connected?", "What's my audio output?")
        expect(Info.SUMMARY, "Hey Rosie, what's my Quest status?", "Show device status")
    }

    @Test fun volume() {
        expect(Volume(LevelChange.Read), "How loud is it?", "What's my volume?", "Is it muted?")
        expect(Volume(LevelChange.Set(30)), "Set volume to thirty percent.", "Set my volume to 30%")
        expect(Volume(LevelChange.Set(30, true)), "Raise volume to 30%",
            "Hey Rosie, could you please turn the media volume up to thirty per cent?")
        expect(Volume(LevelChange.Set(30, false)), "Turn it down to 30%", "Lower the volume to thirty")
        expect(Volume(LevelChange.Set(0)), "Set my volume to zero")
        expect(Volume(LevelChange.Set(100)), "Set the volume to one hundred percent")
        expect(Volume(LevelChange.Adjust(null, false)), "Turn it down.", "Make it quieter", "Lower the volume",
            "Could you turn down the sound, please?")
        expect(Volume(LevelChange.Adjust(null, true)), "Make it louder", "Turn the volume up", "Volume up")
        expect(Volume(LevelChange.Adjust(15, false)), "Turn it down by 15%", "Reduce my volume by fifteen percent",
            "Make it 15% quieter", "Turn audio down fifteen percent", "Lower volume 15%")
        expect(Volume(LevelChange.Adjust(25, true)), "Increase the volume by twenty five per cent",
            "Turn up the volume by twenty-five percent")
        expect(Volume(LevelChange.Mute(true)), "Mute the sound.", "Mute", "Please mute media")
        expect(Volume(LevelChange.Mute(false)), "Unmute.", "Unmute the audio", "Turn the sound on")
        expect(Volume(LevelChange.Mute(true)), "Turn off the sound")
    }

    @Test fun brightness() {
        expect(Brightness(LevelChange.Read), "What’s my brightness?", "How bright is the screen?")
        expect(Brightness(LevelChange.Set(40)), "Set brightness to 40%.", "Set screen brightness to forty",
            "Rosie, change the headset brightness to 40 % please")
        expect(Brightness(LevelChange.Adjust(null, false)), "Dim the screen.", "Make it dimmer", "Lower my brightness")
        expect(Brightness(LevelChange.Adjust(null, true)), "Make it brighter", "Turn the brightness up")
        expect(Brightness(LevelChange.Adjust(13, true)), "Increase brightness by thirteen percent")
        expect(Brightness(LevelChange.Adjust(5, false)), "Dim the display by five percent")
        expect(Brightness(LevelChange.Set(15, false)), "Decrease brightness to 15%")
        expect(Brightness(LevelChange.Set(15, true)), "Brighten my screen to fifteen percent")
    }

    @Test fun backIsRelativeUnlessAnAbsoluteLevelIsGiven() {
        expect(Volume(LevelChange.Adjust(null, true)), "Turn it back up", "Put the volume back up",
            "Could you turn my audio back up, please?", "Turn back up the sound")
        expect(Volume(LevelChange.Adjust(null, false)), "Turn it back down", "Put my volume back down")
        expect(Volume(LevelChange.Adjust(10, false)), "Turn it back down by ten per cent")
        expect(Volume(LevelChange.Set(40, true)), "Turn it back up to forty percent")
        expect(Brightness(LevelChange.Adjust(null, true)), "Turn screen brightness back up")
    }

    @Test fun supportedDestinations() {
        expect(Open.SETTINGS, "Open Quest settings.", "Open quick settings", "Show my headset settings")
        expect(Open.WIFI, "Open Wi-Fi.", "Turn on wifi", "Turn wi fi off", "Disable Wi-Fi")
        expect(Open.BLUETOOTH, "Connect my headphones.", "Turn Bluetooth off.", "Pair my earbuds",
            "Open Bluetooth settings", "Is Bluetooth on?")
        expect(Open.DISPLAY, "Open display settings", "Open brightness settings")
        expect(Open.SOUND, "Take me to sound settings")
        expect(Open.STORAGE, "Open storage settings")
        expect(Open.ACCESSIBILITY, "Open accessibility settings")
        expect(Open.BATTERY, "Open battery settings")
        expect(Open.APPS, "Open application settings")
        expect(Open.NOTIFICATIONS, "Open notification settings")
        expect(Open.HANDS, "Open hand tracking settings")
        expect(Open.FILES, "Open Files.", "Launch the file manager")
        expect(Open.DOWNLOADS, "Show my downloads.")
        expect(Open.MEDIA, "Open media files.")
        expect(Open.ASSISTANT, "Bring Rosie back.", "Return to Rosie", "Open Quest Assistant")
    }

    @Test fun naturalRequestsForSettings() {
        expect(Open.SOUND, "Open sounds settings", "Take me to the audio controls",
            "Where can I adjust the volume?", "Can I get to my sound settings please?",
            "Sounds settings", "Show me where I can change my sound", "Go to audio settings",
            "Sound setting", "I need to change my audio settings", "Pull up the sound options",
            "Open settings for sound", "I'd like the sound settings", "I’d like to open my sound settings.",
            "Rosie, please, open the settings for my audio!", "Where are my volume controls?")
        expect(Open.WIFI, "Go back to Wi-Fi", "Open my Wi‑Fi options", "Settings for the network")
        expect(Open.NOTIFICATIONS, "Show notifications settings", "Can I see my notification preferences?")
        expect(Open.BLUETOOTH, "Where can I manage Bluetooth?", "I'd like the Bluetooth settings")
        expect(Open.APPS, "Get me to the settings for applications")
        expect(Open.HANDS, "Where's the hand tracking settings page?")
        expect(Open.SETTINGS, "Take me back to quick controls")
        expect(Open.STORAGE, "I'd like to see my storage settings")
        expect(Open.DISPLAY, "Show me where to adjust my brightness")
        expect(Open.ACCESSIBILITY, "I want to see the accessibility options")
        expect(Open.BATTERY, "Show me my power settings")
    }

    @Test fun moveBetweenTwoKnownSettingsPages() {
        expect(Open.SOUND, "Open sound settings from Wi-Fi", "Get me out of Wi-Fi and into sound settings",
            "Switch from Wi-Fi to sound", "Go from my network settings to the audio controls")
        expect(Open.WIFI, "Switch from sound settings to Wi-Fi")
        expect(Help.SEPARATE, "Open sounds settings and turn it back up", "Volume down then go to Wi-Fi",
            "Switch from Wi-Fi to sound and back to Wi-Fi")
        reject("Switch from English to audio", "Switch from Wi-Fi to Stremio",
            "Get me out of YouTube and into sound settings", "Open sound settings from a video",
            "Turn it back up if it gets quiet")
    }

    @Test fun keepInstructionsQuestionsAndPlayerAudioOutOfSettings() {
        reject("How do I open sound settings?", "Tell me how to get to the sound settings",
            "Explain the audio settings", "Do not change my audio settings", "Don't turn it back up",
            "I don't want the sound settings", "I said 'Open sounds settings'", "‘Turn it back up’",
            "Search for sound settings", "Look up how to change sound settings", "Open the audio track",
            "Show me audio tracks", "Where can I change my audio language?", "Switch to audio",
            "Audio", "Open audio", "I'd like the switches for permissions", "Open approval settings",
            "Can I get to my settings?", "Open settings for YouTube", "Allow all app permissions",
            "Change my sound settings to maximum", "I need to change my audio settings to Japanese")
    }

    @Test fun explainOnly() {
        expect(Help.RECENTER, "Recenter my view.", "Recentre the headset")
        expect(Help.PASSTHROUGH, "Turn on passthrough.", "Switch passthrough off")
        expect(Help.POWER, "Restart the Quest.", "Turn off my headset", "Reboot the device")
        expect(Help.SEPARATE, "Turn the volume down and lower brightness", "Mute then turn off Bluetooth",
            "Set brightness to 45%, open downloads", "Open Files and then play a show")
        expect(Help.LEVEL, "Set brightness to 110%", "Set volume to -5%", "Set volume to thirty minus five",
            "Turn it down by 0%", "Set volume to 3.5%", "Turn brightness down by 3.14 percent",
            "Set the volume", "Set volume to 20% percent")
    }

    @Test fun preserveExistingControlsAndRejectEmbeddedActions() {
        reject("stop", "stop listening", "mute Rosie", "go to sleep", "sleep", "Open settings", "Settings",
            "Open permissions", "Open audio", "Audio", "Play", "Pause", "Resume", "Go back",
            "Show audio", "Set audio to Japanese", "Change the audio to English", "Set audio tracks to English",
            "Make Stremio 50% bigger", "Close Stremio", "Search YouTube for turn up the volume",
            "Show me how to turn down the volume", "How do I open Quest settings?",
            "Should I set my brightness to 30%?", "Is my volume set to 50%?", "Don't mute the sound",
            "Tell me what “turn it down” means", "\"Set volume to 70%\"", "'Mute the sound'",
            "Turn it down if you hear anything", "Turn\nit up", "Volume up; reboot",
            "Reboot Stremio", "Open settings for Stremio", "Pair my phone", "Buy headphones", "Reset my Quest")
    }
}
