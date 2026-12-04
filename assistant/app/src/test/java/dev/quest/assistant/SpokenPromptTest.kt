package dev.quest.assistant

import org.junit.Assert.*
import org.junit.Test

class SpokenPromptTest {
    @Test fun targetSilenceAndWholeTranscript(){
        assertEquals(2000L,SpokenPrompt.SILENCE_MS)
        val p=SpokenPrompt()
        assertEquals("Hello world",p.finish(" Hello world "))
        assertNull(p.finish("duplicate"))
    }
    @Test fun segmentedTranscriptSendsOnceOnlyAfterCompletion(){
        val p=SpokenPrompt()
        p.segment("Tell me about London");p.segment("and its history")
        assertEquals("Tell me about London and its history",p.draft())
        assertEquals("Tell me about London and its history",p.finish())
        assertNull(p.finish())
        p.segment("late");assertEquals("Tell me about London and its history",p.draft())
    }
    @Test fun cancellationEmptyAndOversizedTranscriptCannotSend(){
        val p=SpokenPrompt();p.segment("unfinished");p.cancel();assertNull(p.finish())
        assertNull(SpokenPrompt().finish("  "))
        assertNull(SpokenPrompt().finish("x".repeat(24001)))
        val oversized=SpokenPrompt();oversized.segment("x".repeat(24000));oversized.segment("x");assertNull(oversized.finish())
    }
    @Test fun normalResultDoesNotDuplicateSegments(){
        val p=SpokenPrompt();p.segment("Hello");assertEquals("Hello world",p.finish("Hello world"))
    }
    @Test fun addressedDictationOptions(){
        assertEquals(UiSpeech("speak"),VoiceUiWords.parse("Assistant speak"))
        assertEquals(UiSpeech("speak"),VoiceUiWords.parse("Assistant ask"))
        assertEquals(UiSpeech("dictate","Hello world"),VoiceUiWords.parse("Assistant dictate Hello world"))
        assertEquals(UiSpeech("draft","Hello world"),VoiceUiWords.parse("Assistant draft Hello world"))
    }
}
