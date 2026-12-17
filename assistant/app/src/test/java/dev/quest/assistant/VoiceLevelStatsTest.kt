package dev.quest.assistant

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceLevelStatsTest {
    private fun VoiceLevelStats.feed(rms: Int, count: Int) {
        val frame = ShortArray(320) { rms.toShort() }
        repeat(count) { add(frame) }
        frame.fill(0)
    }

    private fun VoiceLevelStats.values(): Map<String, Int> {
        val text = summary()
        assertTrue(text.matches(Regex("[A-Za-z0-9]+=[0-9]+( [A-Za-z0-9]+=[0-9]+)*")))
        val fields = text.split(' ')
        val values = fields.associate { it.substringBefore('=') to it.substringAfter('=').toInt() }
        assertEquals(fields.size, values.size)
        assertEquals(values.getValue("f125"), values.getValue("starts"))
        return values
    }

    @Test fun silenceAndFullScaleSamplesRemainDistinct() {
        val s = VoiceLevelStats(false)
        assertTrue(s.values().values.all { it == 0 })
        s.feed(0, 167)
        assertEquals(0, s.nonzero)
        s.feed(-32768, 4)
        s.feed(32767, 4)
        val levels = s.values()
        assertEquals(8, s.nonzero)
        assertEquals(8 * 320, levels["clipped"])
        assertEquals(32768, levels["peak20"])
        assertEquals(32768, s.sustained60)
        assertEquals(0, levels["p95"])
        assertEquals(1, levels["f3000"])
        assertEquals(0, levels["complete"])
    }

    @Test fun nearestRankAndThreeConsecutiveFramesIgnoreIsolatedPeaks() {
        val s = VoiceLevelStats(false)
        s.feed(0, 166)
        for (rms in listOf(900, 900, 20, 140, 180, 160, 170, 15, 50)) s.feed(rms, 1)
        assertEquals(900, s.values()["peak20"])
        assertEquals(15, s.values()["p95"])
        assertEquals(160, s.sustained60)
        assertEquals(1, s.values()["f150"])
        assertEquals(0, s.values()["f175"])
    }

    @Test fun inclusiveFloorAndAdaptiveEndpointSeparateStartFromCompletion() {
        val s = VoiceLevelStats(false)
        s.feed(125, 5)
        s.feed(0, 31)
        assertEquals(1, s.values()["starts"])
        assertEquals(0, s.values()["f150"])
        assertEquals(0, s.values()["complete"])
        s.feed(0, 1)
        assertEquals(1, s.values()["complete"])
        s.feed(125, 4)
        s.feed(0, 32)
        assertEquals(2, s.values()["starts"])
        assertEquals(1, s.values()["complete"])
        s.feed(125, 5)
        s.feed(0, 15)
        s.feed(125, 5)
        s.feed(0, 69)
        assertEquals(1, s.values()["complete"])
        s.feed(0, 1)
        assertEquals(2, s.values()["complete"])
    }

    @Test fun eachFloorAdaptsToItsOwnNoiseHistory() {
        val s = VoiceLevelStats(false)
        s.feed(120, 80)
        s.feed(300, 5)
        s.feed(0, 90)
        val levels = s.values()
        assertEquals(125, levels["minGate"])
        assertTrue(levels.getValue("maxGate") > 400)
        assertEquals(1, levels["f100"])
        assertEquals(0, levels["starts"])
        assertEquals(0, levels["f300"])
    }

    @Test fun alternateProfileChangesThresholdForSameBackground() {
        fun starts(alternate: Boolean): Int {
            val s = VoiceLevelStats(alternate)
            s.feed(100, 80)
            s.feed(300, 5)
            s.feed(0, 90)
            return s.values().getValue("complete")
        }
        assertEquals(0, starts(false))
        assertEquals(1, starts(true))
    }

    @Test fun gatesUseFullRmsPrecisionBeforeRoundingForDisplay() {
        val s = VoiceLevelStats(false)
        // Initial default threshold at floor 100 is 101.25.
        repeat(3) { s.add(ShortArray(320) { if (it == 0) 195 else 101 }) }
        assertEquals(101, s.sustained60)
        assertEquals(1, s.values()["f100"])
        assertEquals(0, s.values()["starts"])
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsIncorrectFrameLength() {
        VoiceLevelStats(false).add(ShortArray(319))
    }
}
