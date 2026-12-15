package dev.quest.assistant

import org.junit.Assert.*
import org.junit.Test

class DecisionTimingTest {
    @Test fun slowSynthesisCannotConsumeTheUsersDecisionTime() {
        val clock=DecisionTiming(100)
        clock.firstReady(8_100)
        assertEquals(45_000L,clock.remaining(8_100))
        clock.firstReady(20_100)
        assertEquals(33_000L,clock.remaining(20_100))
        assertTrue(clock.expired(53_100))
        clock.firstReady(53_101)
        assertEquals(0L,clock.remaining(53_101))
    }
    @Test fun stuckPromptExpiresWithoutArming() {
        val clock=DecisionTiming(0)
        clock.firstReady(45_000)
        assertTrue(clock.expired(45_000))
    }
}
