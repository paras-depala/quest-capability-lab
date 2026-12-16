package dev.quest.assistant

import org.junit.Assert.*
import org.junit.Test

class PlaybackAudioWindowTest {
    private val window=PlaybackAudioWindow()
    private val player=PlaybackTarget(MediaApp.STREMIO,"com.stremio.twod",5)
    private fun heard(time:Long,playing:Boolean=false,target:PlaybackTarget?=player,paused:PlaybackTarget?=null)=
        window.nearby(time,playing,{paused},{target})

    @Test fun bufferingAndReturnKeepOneMediaCapture(){
        assertFalse(heard(0))
        assertTrue(heard(200,true))
        assertTrue(heard(1300))
        assertTrue(heard(8100))
        assertTrue(heard(8200,true))
        assertTrue(heard(20199))
        assertFalse(heard(20200))
    }
    @Test fun confirmedPauseFocusChangeOrHandoffEndsGrace(){
        assertTrue(heard(0,true))
        assertFalse(heard(600,paused=player))
        assertFalse(heard(700))
        assertTrue(heard(800,true))
        assertFalse(heard(1500,target=player.copy(windowId=6)))
        assertTrue(heard(2000,true))
        window.clear()
        assertFalse(heard(2100))
    }
    @Test fun noExtensionForOtherApps(){
        for(target in listOf(null,player.copy(app=MediaApp.YOUTUBE))){
            assertTrue(heard(100,true,target))
            assertTrue(heard(649,target=target))
            assertFalse(heard(650,target=target))
        }
    }
    @Test fun shortReadOnlyStatusPassesButNeverDuringInterruptOrSleep(){
        val session=BackgroundVoiceWindow(0,true)
        for(text in listOf("Status","Status, please","Rosie, status","Are you listening?","Battery level")){
            val v=QuietTranscript(text,.68f,.2f)
            assertTrue(ContinuousVoice.briefAllowed(v,false))
            assertTrue(ContinuousVoice.briefAllowed(v,true))
            assertEquals(BackgroundVoiceWindow.Command.STATUS,session.accept(v,100,false))
            assertNull(session.accept(v,100,true))
        }
        session.sleep()
        assertNull(session.accept(QuietTranscript("Status",.97f,.02f),200,false))
        assertFalse(ContinuousVoice.statusRequest(QuietTranscript("Status",.4f,.02f)))
        assertFalse(ContinuousVoice.statusRequest(QuietTranscript("Status",.9f,.7f)))
    }
    @Test fun secondaryPassCannotInventAnAction(){
        val first=QuietTranscript("statue",.9f,.1f)
        assertTrue(ContinuousVoice.retryLocalStatus(first))
        val status=QuietTranscript("Status",.93f,.1f)
        assertEquals(status,ContinuousVoice.recoverStatus(first,status))
        for(text in listOf("pause","resume","search","play","approve","stop","status and stop","don't check status")){
            val second=QuietTranscript(text,.95f,.05f)
            assertFalse(ContinuousVoice.retryLocalStatus(second))
            assertEquals(first,ContinuousVoice.recoverStatus(first,second))
        }
    }
}
