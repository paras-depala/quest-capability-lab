package dev.quest.assistant

import org.junit.Assert.*
import org.junit.Test

class StremioPlayerTest {
    private val controls = listOf("Subtitles", "Audio Tracks", "Playback Speed")
    private val episode = StremioEpisode(EpisodeNumber(1, 1), "Pilot")
    private val series = StremioSeries("tt1234567","Test Show",listOf(episode))

    @Test fun onlyAcceptPlayerTimersWithConfirmedControls() {
        val labels = controls + listOf("00:19", "58:06")
        assertEquals(StremioPlayer.Clock(19,3486), StremioPlayer.clock(labels))
        assertEquals(StremioPlayer.Clock(3701,4000), StremioPlayer.clock(controls + listOf("1:01:41","1:06:40")))
        assertNull(StremioPlayer.clock(labels.drop(1)))
        assertNull(StremioPlayer.clock(labels+"00:22"))
        assertNull(StremioPlayer.clock(controls + listOf("00:60","58:06")))
        assertNull(StremioPlayer.clock(controls + listOf("58:06","00:19")))
    }

    @Test fun ignoreStaleWindowSeekAndPausedPosition() {
        val player = StremioPlayer()
        fun sample(id: Int, pos: Int, now: Long, duration: Int = 3500) =
            player.advancing(id,StremioPlayer.Clock(pos,duration),now)
        assertFalse(sample(2,5,1000))
        assertFalse(sample(2,5,1650))
        assertTrue(sample(2,6,2300))
        assertFalse(sample(3,7,2950))
        assertFalse(sample(3,30,3600))
        assertFalse(sample(3,31,4250,4000))
        assertFalse(sample(3,32,12000,4000))
    }

    @Test fun exactSeriesAndUnambiguousEpisodeRequired() {
        fun matched(vararg labels: String) = StremioPlayer.matches(labels.toList(),series,episode)
        assertTrue(matched("Test Show","S01E01 – Pilot"))
        assertTrue(matched("Test Show 1x01 Pilot"))
        assertTrue(matched("Test Show - S01E01 - Pilot"))
        assertFalse(matched("Another Test Show","S1E1"))
        assertFalse(matched("Test Show","S01E02"))
        assertFalse(matched("Test Show","S1E1 S1E2"))
        assertFalse(matched("Test Show"))
    }

    @Test fun noRepeatedOrLateReveal() {
        val player = StremioPlayer()
        assertFalse(player.mayReveal(4500,0,false))
        assertFalse(player.mayReveal(1000,0,true))
        assertTrue(player.mayReveal(4500,0,true))
        assertTrue(player.revealDown)
        player.revealed(4500)
        assertFalse(player.revealDown)
        assertFalse(player.mayReveal(5000,0,true))
        assertFalse(player.mayReveal(11000,0,true))
        for (now in listOf(15500L,26500L,37500L,48500L)) {
            assertTrue(player.mayReveal(now,0,true))
            player.revealed(now)
        }
        assertFalse(player.mayReveal(55000,0,true))
        assertFalse(StremioPlayer().mayReveal(57000,0,true))
    }
}
