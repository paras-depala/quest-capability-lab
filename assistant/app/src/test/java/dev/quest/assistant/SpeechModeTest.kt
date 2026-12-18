package dev.quest.assistant

import org.junit.Assert.*
import org.junit.Test

class SpeechModeTest {
    @Test fun restoresSavedModeOrDefaultsToSmart(){
        assertSame(SpeechMode.SMART,SpeechMode.restore(null))
        assertSame(SpeechMode.SMART,SpeechMode.restore("obsolete"))
        for(mode in SpeechMode.entries){
            assertSame(mode,SpeechMode.restore(mode.name))
            assertSame(mode,mode.next().next().next())
            assertNotSame(mode,mode.next())
        }
    }

    @Test fun speechModeCannotGrantPermissionOrReviveCancelledWork(){
        val replies=ReplySpeech()
        for(mode in SpeechMode.entries){
            replies.publish(mode=mode,enabled=false)
            assertFalse(replies.claim(replies.serial))
            replies.publish(mode=mode,cancelled=true)
            assertFalse(replies.claim(replies.serial))
        }
    }

    @Test fun quietRoutineResultsStillHaveOneVisibleReply(){
        val replies=ReplySpeech()
        for(mode in SpeechMode.entries){
            for(evidence in MediaEvidence.entries){
                val routine=evidence in listOf(MediaEvidence.MATCHING_RESULTS,MediaEvidence.MOVED,
                    MediaEvidence.MENU,MediaEvidence.PAUSED,MediaEvidence.RESUMED,
                    MediaEvidence.PLAYER_CONTROL,MediaEvidence.TRACK)
                val before=replies.serial
                replies.publish(mode=mode,routine=SpeechMode.routine(evidence))
                assertEquals(before+1,replies.serial)
                assertEquals("$mode $evidence",mode==SpeechMode.FULL||mode==SpeechMode.SMART&&!routine,
                    replies.claim(replies.serial))
                assertFalse(replies.claim(replies.serial))
            }
            replies.publish(episodePlaying=true,mode=mode)
            assertEquals(mode==SpeechMode.FULL,replies.claim(replies.serial))
        }
    }

    @Test fun localCommandsWorkDuringMediaAndAreNeverPrompts(){
        val phrases=mapOf(
            "Rosie, stop talking back." to UiSpeech("reply mode","SILENT"),
            "Turn spoken replies on" to UiSpeech("reply mode","FULL"),
            "Switch to smart voice" to UiSpeech("reply mode","SMART"),
            "Stay silent while I’m watching something." to UiSpeech("reply mode","SMART"),
            "Stay silent while I'm watching something" to UiSpeech("reply mode","SMART"),
            "Read your last response" to UiSpeech("read"))
        for((text,command) in phrases){
            val value=QuietTranscript(text,.45f,.35f)
            assertEquals(text,command,SpeechMode.command(text))
            assertTrue(text,RoutineControls.retain(value,true))
            assertTrue(text,ContinuousVoice.accept(value,true,false,""))
            assertEquals(text,ContinuousVoice.Rejection.ECHO,ContinuousVoice.rejection(value,true,false,text))
            assertEquals(text,VoiceTurn.Control(command),VoiceTurnRouter.route(value,false,false,true,media=true))
            for(weak in listOf(value.copy(confidence=.44f),value.copy(noSpeech=.36f))){
                assertFalse(text,ContinuousVoice.accept(weak,true,false,""))
                assertTrue(text,VoiceTurnRouter.route(weak,false,false,true,media=true) is VoiceTurn.Ignored)
            }
        }
    }

    @Test fun cancellationAndMicrophoneCommandsRemainDistinct(){
        for((text,verb) in mapOf("Stop talking" to "stop","Stop listening" to "mute","Mute Rosie" to "mute")){
            assertNull(SpeechMode.command(text))
            assertEquals(VoiceTurn.Control(UiSpeech(verb)),
                VoiceTurnRouter.route(QuietTranscript(text,.9f,.05f),false,true,true))
        }
        for(other in listOf("Search YouTube for full replies","Do not stop talking back",
            "Rosie, “turn spoken replies on”", "How do I switch to smart voice?")){
            assertNull(other,SpeechMode.command(other))
        }
    }

    @Test fun addressedDictationOptions(){
        assertEquals(UiSpeech("speak"),VoiceUiWords.parse("Assistant speak"))
        assertEquals(UiSpeech("speak"),VoiceUiWords.parse("Assistant ask"))
        assertEquals(UiSpeech("dictate","Hello world"),VoiceUiWords.parse("Assistant dictate Hello world"))
        assertEquals(UiSpeech("draft","Hello world"),VoiceUiWords.parse("Assistant draft Hello world"))
    }
}
