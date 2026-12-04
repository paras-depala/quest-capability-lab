package dev.quest.assistant
import org.junit.Assert.*
import org.junit.Test
class VoiceUiWordsTest{
    @Test fun onlyExplicitAddressedCommands(){
        assertNull(VoiceUiWords.parse("open YouTube"))
        assertNull(VoiceUiWords.parse("do not approve"))
        assertEquals(UiSpeech("ask","What is my battery"),VoiceUiWords.parse("Assistant ask What is my battery? "))
        assertEquals(UiSpeech("click","Permissions"),VoiceUiWords.parse("Assistant click Permissions"))
        assertEquals(UiSpeech("choose","Movement","Follow"),VoiceUiWords.parse("Hey Assistant choose Movement to Follow"))
        assertEquals(UiSpeech("type","Cooldown","1000"),VoiceUiWords.parse("Assistant type Cooldown to 1000"))
        assertEquals(UiSpeech("check","Installed apps"),VoiceUiWords.parse("Assistant check Installed apps"))
        assertNull(VoiceUiWords.consensus(listOf("Assistant click delete","Assistant click save"),null))
        assertNull(VoiceUiWords.consensus(listOf("Assistant click delete"),floatArrayOf(.5f)))
    }
}
