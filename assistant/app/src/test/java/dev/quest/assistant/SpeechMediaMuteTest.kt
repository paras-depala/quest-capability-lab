package dev.quest.assistant

import org.junit.Assert.*
import org.junit.Test

class SpeechMediaMuteTest {
    private var level=12
    private var muted=false
    private var available=true
    private var ignore=false
    private val calls=mutableListOf<Boolean>()
    private val events=mutableListOf<String>()
    private val target=PlaybackTarget(MediaApp.STREMIO,"com.stremio.twod",1)
    private val controller=SpeechMediaMute(
        {SpeechMediaMute.State(muted,if(muted)0 else level,available)},
        {calls.add(it);if(!ignore)muted=it},
        {events.add(it)}
    )
    @Test fun mutesExactlyOnceAndRestoresOnEndAndHandoff(){
        controller.begin(0,target)
        controller.begin(100,target)
        assertTrue(controller.active)
        controller.check(300,target,true)
        assertTrue(muted)
        controller.release()
        controller.release()
        assertFalse(muted)
        val youtube=PlaybackTarget(MediaApp.YOUTUBE,MediaApp.YOUTUBE.packages.first(),3)
        controller.begin(400,youtube)
        controller.check(500,target,true)
        assertFalse(controller.active)
        assertEquals(listOf(true,false,true,false),calls)
        assertEquals(listOf("on","off","on","off"),events)
        assertEquals(12,level)
    }
    @Test fun noUnmuteOfExistingSilenceOrUnknownPlayer(){
        muted=true
        controller.begin(0,target)
        controller.release()
        assertTrue(muted)
        muted=false
        level=0
        controller.begin(1,target)
        level=5
        controller.begin(2,null)
        controller.begin(3,target.copy(packageName="wrong"))
        available=false
        controller.begin(4,target)
        controller.release()
        assertTrue(calls.isEmpty())
    }
    @Test fun expiryAndRevocationRestoreMute(){
        controller.begin(0,target)
        controller.check(28000,target,true)
        assertFalse(muted)
        controller.begin(29000,target)
        controller.check(29001,target,false)
        assertFalse(muted)
    }
    @Test fun manualOverrideWinsAndIgnoredWriteNeverUnmutes(){
        controller.begin(100,target)
        muted=false
        level=6
        controller.check(150,target,true)
        controller.release()
        assertEquals(listOf(true),calls)
        assertEquals("override",events.last())
        ignore=true
        controller.begin(300,target)
        controller.release()
        controller.begin(600,target)
        assertEquals(listOf(true,true),calls)
        assertEquals("unavailable",events.last())
    }
    @Test fun transientRestoreFailureIsRetriedButNeverRepeatedAfterSuccess(){
        controller.begin(0,target)
        ignore=true
        controller.release()
        assertTrue(controller.active)
        ignore=false
        controller.check(800,target,true)
        controller.check(1000,target,true)
        assertFalse(muted)
        assertEquals(listOf(true,false,false),calls)
    }
    @Test fun releaseRetryIsBounded(){
        controller.begin(0,target)
        ignore=true
        repeat(8){controller.release()}
        assertEquals(4,calls.size)
        assertEquals("restore_failed",events.last())
    }
}
