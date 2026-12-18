package dev.quest.assistant

import org.junit.Assert.*
import org.junit.Test

class RoomSelectionTest {
    private val room = RoomSelection()

    @Test fun repeatAndReturnDuringCooldownStillSelectBothAvatars() {
        room.focus(true)
        val ticket = checkNotNull(room.ticket())
        val cooldown = 180_000L
        assertTrue(room.choose(ticket, "Chat", 100L, cooldown))
        assertTrue(room.choose(ticket, "Work", 200L, cooldown))
        assertTrue(room.choose(ticket, "Work", 250L, cooldown))
        assertTrue(room.choose(ticket, "Chat", 300L, cooldown))
        assertEquals(100L, room.reactionAt("Chat"))
        assertEquals(200L, room.reactionAt("Work"))
    }

    @Test fun reactionTimerIsPerAvatarAndNeverSlidesOnSuppressedAnimation() {
        room.focus(true)
        val ticket = checkNotNull(room.ticket())
        assertTrue(room.choose(ticket, "Chat", 100L, 1_000L))
        assertTrue(room.choose(ticket, "Work", 500L, 1_000L))
        assertTrue(room.choose(ticket, "Chat", 1_099L, 1_000L))
        assertEquals(100L, room.reactionAt("Chat"))
        assertTrue(room.choose(ticket, "Chat", 1_100L, 1_000L))
        assertEquals(1_100L, room.reactionAt("Chat"))
        assertEquals(500L, room.reactionAt("Work"))
        assertTrue(room.choose(ticket, "Work", 1_101L, 0L))
        assertEquals(1_101L, room.reactionAt("Work"))
    }

    @Test fun focusLossInvalidatesPendingPicksEvenAfterTheRoomReturns() {
        assertNull(room.ticket())
        assertFalse(room.choose(0L, "Chat", 10L, 0L))
        room.focus(true)
        val pending = checkNotNull(room.ticket())
        room.focus(true)
        assertEquals(pending, room.ticket())
        room.focus(false)
        assertNull(room.ticket())
        assertFalse(room.choose(pending, "Work", 100L, 0L))
        room.focus(true)
        val current = checkNotNull(room.ticket())
        assertNotEquals(pending, current)
        assertFalse(room.choose(pending, "Chat", 200L, 0L))
        assertNull(room.reactionAt("Work"))
        assertNull(room.reactionAt("Chat"))
        assertTrue(room.choose(current, "Chat", 210L, 1_000L))
        assertEquals(210L, room.reactionAt("Chat"))
    }

    @Test fun invalidNamesCannotChangeSelectionOrCreateReactionState() {
        room.focus(true)
        val ticket = checkNotNull(room.ticket())
        for (name in listOf("", "chat", "Work ", "Chat avatar", "Chat and Work", "Other")) {
            assertFalse(room.choose(ticket, name, 100L, 0L))
            assertNull(room.reactionAt(name))
        }
        assertTrue(room.choose(ticket, "Work", 101L, 1_000L))
        assertEquals(101L, room.reactionAt("Work"))
    }

    @Test fun animationSettlesOnceOnFocusLossAndReactsImmediatelyToRecenter() {
        val clock=RoomAnimationClock()
        assertTrue(clock.update(0,false,true))
        assertFalse(clock.update(100,false,false))
        assertTrue(clock.update(101,true,false))
        assertFalse(clock.update(135,true,false))
        assertTrue(clock.update(136,true,false))
        assertTrue(clock.update(137,false,false))
        assertFalse(clock.update(800,false,false))
        assertTrue(clock.update(801,false,true))
        assertTrue(clock.update(802,true,false))
        assertTrue(clock.update(803,true,true))
    }
}
