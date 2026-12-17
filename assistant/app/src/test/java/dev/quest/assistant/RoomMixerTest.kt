package dev.quest.assistant

import org.junit.Assert.*
import org.junit.Test

class RoomMixerTest {
    private val game = RoomMixer.Player(1, true, false)
    private val scene = RoomMixer.Player(2, false, true)
    private val external = RoomMixer.Player(3, false, true)
    private val speech = RoomMixer.Player(4, false, false)
    private val baseline = listOf(game)
    private val ready = listOf(game, scene)

    @Test fun onlyTheSamePlayerInTheFocusedRoom() {
        val gate = RoomMixer(baseline, ready, 740, true)
        assertTrue(gate.matches(listOf(scene.copy()), true))
        assertTrue(gate.matches(ready, true))
        assertFalse(gate.matches(ready, false))
        assertFalse(gate.matches(null, true))
        assertFalse(gate.matches(emptyList(), true))
        assertFalse(gate.matches(listOf(external), true))
        assertFalse(gate.matches(listOf(scene.copy(unknownMedia = false)), true))
    }

    @Test fun doesNotHideMediaOrSpeechAndNeverLearnsReplacements() {
        val gate = RoomMixer(baseline, ready, 150, true)
        assertFalse(gate.matches(ready + speech, true))
        assertFalse(gate.matches(ready + external, true))
        assertFalse(gate.matches(listOf(external), true))
        assertTrue(gate.matches(ready, true))
    }

    @Test fun rejectsAmbiguousStartupOrPreexistingAudio() {
        for (before in listOf(null, ready, baseline + external, baseline + speech, listOf(game.copy(key = 2)))) {
            assertFalse(RoomMixer(before, ready, 220, true).matches(ready, true))
        }
        for (after in listOf(null, baseline, ready + external, ready + speech, listOf(speech))) {
            assertFalse(RoomMixer(baseline, after, 220, true).matches(ready, true))
        }
    }

    @Test fun cannotLearnFromLateMediaOrAnEnabledScene() {
        assertFalse(RoomMixer(baseline, ready, 5001, true).matches(ready, true))
        assertFalse(RoomMixer(baseline, ready, -1, true).matches(ready, true))
        assertFalse(RoomMixer(baseline, ready, 100, false).matches(ready, true))
    }
}
