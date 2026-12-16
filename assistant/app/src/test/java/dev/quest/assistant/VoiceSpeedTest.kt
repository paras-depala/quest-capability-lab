package dev.quest.assistant

import org.junit.Assert.*
import org.junit.Test
import java.time.ZonedDateTime

class VoiceSpeedTest {
    @Test fun localAnswersUseExactArithmetic(){
        assertEquals("8.",QuickAnswer.answer("What's three plus five?"))
        assertEquals("8.",QuickAnswer.answer("What is 3+5?"))
        assertEquals("Minus 5.",QuickAnswer.answer("What is seven minus 12?"))
        assertEquals("0.125.",QuickAnswer.answer("Calculate one divided by eight"))
        assertEquals("180.",QuickAnswer.answer("9 times twenty"))
    }

    @Test fun neverApproximateOrStealAnotherTurn(){
        for(words in listOf("1 divided by 3","2 divided by 0","2020 - 2022","what time is it in Paris",
                "one plus too","one plus two times three","Play 3+5 on Stremio","Explain two plus two",
                "what is two plus three and tell me a story","what is minus 2 plus 3","what time was it")){
            assertNull(words,QuickAnswer.answer(words))
        }
    }

    @Test fun localClockUsesSuppliedZone(){
        val now=ZonedDateTime.parse("2026-12-16T21:03:00+09:00")
        assertEquals("9:03 PM.",QuickAnswer.answer("What time is it?",now))
        assertEquals("Wednesday, 16 December 2026.",QuickAnswer.answer("What's today's date?",now))
    }

    @Test fun earlyAudioMustMatchTheCompletedFirstPart(){
        val full="The moon was silver. Beyond the hills a tiny fox stirred."
        val lead=Narration.opening(full.take(30))
        assertEquals("The moon was silver.",lead)
        assertEquals(lead,Narration.quickParts(full).first())
        assertNotEquals(lead,Narration.quickParts(full.replace("silver","gold")).first())
        assertNull(Narration.opening("Half a word"))
    }

    @Test fun shorterOpeningStillPreservesEveryWord(){
        val sentence="A very quiet winter night settled over the fields and the distant forest. "
        val full=sentence.repeat(14).trim()
        val parts=Narration.quickParts(full).toList()
        assertTrue(parts.first().length<=28)
        assertEquals(full,parts.joinToString(" "))
        val word="a".repeat(47)
        assertNull(Narration.opening(word))
        assertEquals(word,Narration.quickParts("$word followed by a pause.").first())
    }
}
