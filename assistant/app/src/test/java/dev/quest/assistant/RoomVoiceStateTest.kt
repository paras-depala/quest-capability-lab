package dev.quest.assistant

import org.junit.Assert.*
import org.junit.Test

class RoomVoiceStateTest {
    @Test fun replyDisabledOrSupersededNeverReplaysOnReturn() {
        val room = RoomVoiceState()
        val replies = ReplySpeech()
        room.update(true, false, "A", 0)
        replies.publish()
        assertFalse(room.claim(1, false, replies::claim))
        assertFalse(room.claim(1, true, replies::claim))
        replies.publish()
        room.update(true, false, "B", 2)
        assertFalse(room.claim(2, true, replies::claim))
        replies.publish(cancelled = true)
        assertFalse(room.claim(3, true, replies::claim))
        replies.publish(episodePlaying = true)
        assertFalse(room.claim(4, true, replies::claim))
        replies.publish()
        assertTrue(replies.claim(5))
        assertFalse(room.claim(5, true, replies::claim))
        replies.publish()
        assertTrue(room.claim(6, true, replies::claim))
        assertFalse(replies.claim(6))
    }

    @Test fun editingWhileWaitingAndCancellationKeepTheDraft() {
        val draft = RoomDraft()
        draft.typed("draft", 7)
        assertFalse(draft.completed("draft", 7))
        assertFalse(draft.completed("draft", 8))
        draft.typed("draft", 8)
        assertFalse(draft.completed("draft changed while waiting", 9))
        draft.typed("revised", 9)
        assertTrue(draft.completed("revised", 10))
        assertFalse(draft.completed("revised", 11))
    }

    @Test fun timingTracksActualPlaybackAndDoesNotLeakFutureSamples() {
        val pcm = ShortArray(24000) { if (it < 12000) 0 else Short.MIN_VALUE }
        val quiet = requireNotNull(SpeechFrame.at(pcm, 0, 24000))
        assertEquals(0f, quiet.level, 0f)
        val speech = requireNotNull(SpeechFrame.at(pcm, 12000, 24000))
        assertEquals(500L, speech.positionMs)
        assertEquals(1000L, speech.durationMs)
        assertEquals(1f, speech.level, 0f)
        assertNull(SpeechFrame.at(pcm, 24000, 24000))
        assertNull(SpeechFrame.at(pcm, -1, 24000))
    }
}
