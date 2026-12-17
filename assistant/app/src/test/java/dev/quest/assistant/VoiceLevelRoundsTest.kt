package dev.quest.assistant

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceLevelRoundsTest {
    @Test fun compareRecognizedOperationsSeparatelyFromScore() {
        VoiceLevelRounds.prompts.forEachIndexed { i,phrase ->
            val weak=VoiceLevelRounds.grade(i,QuietTranscript(phrase,.4499f,.3501f))
            assertTrue(weak.match&&weak.control)
            assertEquals(44,weak.score)
            assertEquals(36,weak.silence)
            assertEquals("score=45 silence=35 match=1 control=1",
                VoiceLevelRounds.grade(i,QuietTranscript(phrase,.45f,.35f)).log())
        }
    }
    @Test fun mediaCanNameAControlButMustNotCountAsAPromptMatch(){
        val media=VoiceLevelRounds.dialogue.mapIndexed { i,phrase ->
            VoiceLevelRounds.grade(i,QuietTranscript(phrase,.98f,.01f))
        }
        assertEquals(listOf(false,false,false,true),media.map{it.control})
        assertTrue(media.none{it.match})
        assertEquals("score=-1 silence=-1 match=0 control=0",VoiceLevelRounds.grade(0,null).log())
        assertEquals("score=-1 silence=-1 match=0 control=0",
            VoiceLevelRounds.grade(0,QuietTranscript("Pause",Float.NaN,.1f)).log())
        assertEquals("score=99 silence=0 match=0 control=0",
            VoiceLevelRounds.grade(0,QuietTranscript("Don't pause",.99f,0f)).log())
    }
}
