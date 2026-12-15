package dev.quest.assistant

import org.junit.Assert.*
import org.junit.Test

class OfflineSpeechTest {
    @Test fun boundedEnglishKeepsRequestAndDecisionInOrder() {
        val prompt = "Play Overlord season 1 episode 1? Say Approve or Deny after this message."
        assertEquals(listOf(prompt), SpeechParts.chunks(prompt))
        assertEquals(listOf("I'm listening. Battery 80%."), SpeechParts.chunks("I’m listening.\nBattery 80%."))
        assertEquals(emptyList<String>(), SpeechParts.chunks("\u0000 🎤 ..."))
        val long = "a".repeat(620) + " next episode"
        val parts = SpeechParts.chunks(long)
        assertTrue(parts.all { it.length in 1..220 && it.all { c -> c.code in 32..126 } })
        assertEquals(long, parts.joinToString(""))
    }

    @Test fun speechPromptNeverCountsAsConsent() {
        val prompt = "Play the next episode in Stremio? Say Approve or Deny."
        assertNull(ApprovalWords.local(QuietTranscript(prompt, 1f, 0f)))
        assertNull(ApprovalWords.local(QuietTranscript("Approve", .4f, .1f)))
        assertEquals(VoiceDecision.APPROVE, ApprovalWords.local(QuietTranscript("Approve.", .96f, .1f)))
        assertEquals(VoiceDecision.DENY, ApprovalWords.local(QuietTranscript("Deny", .96f, .1f)))
    }
}
