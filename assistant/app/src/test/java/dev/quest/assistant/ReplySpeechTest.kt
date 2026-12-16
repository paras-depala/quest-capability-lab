package dev.quest.assistant

import org.junit.Assert.*
import org.junit.Test

class ReplySpeechTest {
    @Test fun successfulEpisodeIsSilentAcrossPanelAndBackground(){
        val speech=ReplySpeech()
        speech.publish()
        val old=speech.serial
        assertTrue(speech.claim(old))
        speech.publish(episodePlaying=true)
        val playback=speech.serial
        assertTrue(playback>old)
        speech.release(old)
        assertFalse(speech.claim(playback))
        speech.release(playback)
        assertFalse(speech.claim(playback))
        speech.publish()
        assertFalse(speech.claim(playback))
        assertTrue(speech.claim(speech.serial))
        assertFalse(speech.claim(speech.serial))
    }

    @Test fun handoffStillWorksForOrdinaryRepliesAndFailures(){
        val speech=ReplySpeech()
        assertFalse(speech.claim(0))
        speech.publish(cancelled=true)
        assertFalse(speech.claim(speech.serial))
        speech.publish()
        val current=speech.serial
        assertTrue(speech.claim(current))
        speech.release(current)
        assertTrue(speech.claim(current))
    }

    @Test fun localPlaybackNeedsAnObservedEpisode(){
        val episode=StremioEpisodeCursor("tt1234567","Example",EpisodeNumber(1,2))
        val playing=MediaOutcome("any text",MediaEvidence.PLAYER_CONTROL,episode=episode)
        assertTrue(playing.episodePlaying)
        assertFalse(playing.copy(evidence=MediaEvidence.UNVERIFIED).episodePlaying)
        assertFalse(playing.copy(episode=null).episodePlaying)
    }
}
