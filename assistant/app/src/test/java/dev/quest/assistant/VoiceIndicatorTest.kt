package dev.quest.assistant

import org.junit.Assert.*
import org.junit.Test

class VoiceIndicatorTest {
    @Test fun panelOnlyExplainsHowToFollowThePlayer() {
        assertTrue(VoiceIndicator.line(true,"Listening","",false,null).contains("Panel only"))
        assertTrue(VoiceIndicator.line(true,"Paused","",false,null).contains("Keep listening in other apps"))
    }
    @Test fun grantAloneIsNotRecording() {
        for (state in listOf(null, "", VoiceIndicator.PANEL_OWNER, VoiceIndicator.OPENING,
            "Screen off · microphone paused", "Microphone unavailable · waiting for access")) {
            val line=VoiceIndicator.line(true,"Paused"," · mic 42",true,state)
            assertFalse(line.contains("Microphone listening"))
            assertFalse(line.contains("42"))
            if (!state.isNullOrBlank() && state!=VoiceIndicator.PANEL_OWNER) assertTrue(line.contains(state))
        }
    }
    @Test fun liveServiceReplacesPausedPanelUntilReturn() {
        val live=VoiceIndicator.line(true,"Paused","",true,VoiceIndicator.READY)
        assertTrue(live.contains("Microphone listening"))
        assertFalse(live.contains("Paused"))
        assertTrue(VoiceIndicator.line(true,"Listening"," · mic 42",true,VoiceIndicator.PANEL_OWNER).contains("42"))
    }
    @Test fun revokedOrStoppedIgnoresOldRecorder() {
        assertEquals("Voice Mode: Off",VoiceIndicator.line(false,"Paused","",true,VoiceIndicator.READY))
        assertFalse(VoiceIndicator.line(true,"Paused","",false,VoiceIndicator.READY).contains("Microphone listening"))
    }
}
