package dev.quest.assistant

import org.junit.Assert.*
import org.junit.Test

class QuestControlTest {
    private val initial=QuestBrightness.State(92,true)
    private var state:QuestBrightness.State?=initial
    private var writes=0
    private var polls=0
    private fun runChange(change:LevelChange,allowed:()->Boolean={true},
                          after:(Int)->Unit={state=QuestBrightness.State(it,true)}):String =
        QuestBrightness.apply(change,{state},allowed,{old,next->
            assertEquals(initial.raw,old)
            writes++
            after(next)
            true
        },{polls++})

    @Test fun systemLevelAndQuantization(){
        assertEquals(36,initial.percent)
        assertNull(QuestBrightness.argument(0))
        assertNull(QuestBrightness.argument(13))
        assertNull(QuestBrightness.argument(256))
        assertEquals("1.0",QuestBrightness.argument(255))
        assertEquals(0.35826772,QuestBrightness.argument(92)!!.toDouble(),.00001)
        assertEquals("Brightness is 36 percent.",runChange(LevelChange.Read))
        assertEquals(0,writes)
        assertEquals("Brightness is 26 percent.",runChange(LevelChange.Adjust(null,false)))
        assertEquals(1,writes)
        assertEquals(2,polls)
    }

    @Test fun noRetryOrReverseDirection(){
        runChange(LevelChange.Set(0))
        runChange(LevelChange.Set(108))
        runChange(LevelChange.Set(50,false))
        runChange(LevelChange.Set(35,true))
        runChange(LevelChange.Adjust(0,true))
        runChange(LevelChange.Set(36))
        assertEquals(0,writes)
        assertTrue(runChange(LevelChange.Set(30),after={}).contains("unconfirmed"))
        assertEquals(1,writes)
        assertEquals(6,polls)
    }

    @Test fun cancelledOrChangedSettings(){
        state=null
        assertTrue(runChange(LevelChange.Read).contains("unavailable"))
        state=initial.copy(manual=false)
        assertTrue(runChange(LevelChange.Set(25)).contains("Automatic"))
        state=initial
        var calls=0
        runChange(LevelChange.Set(50),{++calls==1})
        runChange(LevelChange.Set(50),{if(++calls>3)state=initial.copy(raw=98);true})
        assertEquals(0,writes)
        state=initial
        assertTrue(runChange(LevelChange.Set(50),after={state=initial.copy(raw=102)}).contains("unconfirmed"))
        assertEquals(1,writes)
    }

    @Test fun routesWithoutChatOrMediaModel(){
        for(phrase in listOf("Turn it down","Set the volume to forty percent","Volume up","Volume down",
            "What is my brightness","Open Quest settings","Am I online","Open Wi-Fi","How much space is left")){
            val clip=QuietTranscript(phrase,.94f,.02f)
            assertNotNull(QuestCommand.parse(phrase))
            assertTrue(ContinuousVoice.accept(clip,true,false,""))
            assertEquals(VoiceTurn.Prompt(phrase),VoiceTurnRouter.route(clip,false,false,false))
            assertTrue(VoiceTurnRouter.route(clip,false,true,true) is VoiceTurn.Ignored)
            for(score in listOf(0f,.01f,.49f,.59f,.79f,1f)){
                val weak=clip.copy(confidence=score)
                assertEquals(QuestCommand.parse(phrase),QuestControl.spoken(weak,true))
                assertEquals(VoiceTurn.Prompt(phrase),VoiceTurnRouter.route(weak,false,false,true,media=true))
                assertTrue(ContinuousVoice.accept(weak,true,false,""))
                assertFalse(ContinuousVoice.accept(weak,true,false,phrase))
            }
            assertFalse(ContinuousVoice.accept(clip,true,false,phrase))
            assertFalse(ContinuousVoice.accept(clip.copy(noSpeech=.4f),true,false,""))
        }
    }

    @Test fun silenceAndInvalidMetricsStillBlockHeadsetRequests(){
        val quiet=QuietTranscript("Volume down",0f,.45f)
        val playing=quiet.copy(noSpeech=.35f)
        assertNotNull(QuestControl.spoken(quiet))
        assertNull(QuestControl.spoken(quiet,true))
        assertNotNull(QuestControl.spoken(playing,true))
        assertTrue(ContinuousVoice.accept(quiet,false,false,""))
        assertFalse(ContinuousVoice.accept(quiet,true,false,""))
        assertTrue(VoiceTurnRouter.route(quiet,false,false,true,media=true) is VoiceTurn.Ignored)
        assertFalse(QuietDecoder.retain(quiet,32000,false,false,true))
        assertTrue(QuietDecoder.retain(playing,32000,false,false,true))
        assertFalse(QuietDecoder.retain(quiet,32000,false,false,false,media=true))
        assertNull(QuestControl.spoken(null))
        for(bad in listOf(-.01f,1.01f,Float.NaN,Float.NEGATIVE_INFINITY,Float.POSITIVE_INFINITY)){
            assertNull(QuestControl.spoken(playing.copy(confidence=bad)))
            assertNull(QuestControl.spoken(playing.copy(noSpeech=bad)))
        }
        for(ineligible in listOf(quiet.copy(confidence=.98f,noSpeech=.451f),
            quiet.copy(confidence=.98f,recoveredTrack=PlayerCommand(PlayerOp.SHOW)))){
            assertNull(QuestControl.spoken(ineligible))
            assertFalse(ContinuousVoice.accept(ineligible,false,false,""))
            assertTrue(VoiceTurnRouter.route(ineligible,false,false,true) is VoiceTurn.Ignored)
        }
    }

    @Test fun briefCommandsNeverTurnIntoOtherActionsOrRetries(){
        val clip=QuietTranscript("Unmute",.1f,.1f)
        assertFalse(clip.usableForPrompt())
        assertFalse(clip.usableForControl())
        assertTrue(ContinuousVoice.briefAllowed(clip,false))
        assertTrue(ContinuousVoice.briefAllowed(clip,true,true))
        assertFalse(ContinuousVoice.briefAllowed(clip.copy(noSpeech=.36f),false))
        assertTrue(VoiceTurnRouter.route(clip,true,false,true) is VoiceTurn.Ignored)
        assertTrue(VoiceTurnRouter.route(clip,false,false,true,interruptOnly=true) is VoiceTurn.Ignored)
        assertTrue(VoiceTurnRouter.route(clip,false,true,true) is VoiceTurn.Ignored)
        for(paused in listOf(false,true))for(brief in listOf(false,true)){
            assertNull(ContinuousVoice.retryMode(clip,true,32000,paused,brief,true))
            assertNull(ContinuousVoice.retryMode(clip,false,32000,paused,brief,true))
        }
        for(phrase in listOf("Approve","Deny","Stop","Stop listening","Mute Rosie","Pause","Open audio tracks",
            "Search YouTube for volume down","Don't mute the sound","Explain how to mute the sound","What is 2 plus 2")){
            val other=clip.copy(text=phrase)
            assertNull(QuestControl.spoken(other))
            assertTrue(VoiceTurnRouter.route(other,false,false,true) is VoiceTurn.Ignored)
            assertFalse(ContinuousVoice.accept(other,true,false,""))
            assertFalse(ContinuousVoice.briefAllowed(other,false,true))
        }
    }

    @Test fun avoidRelayOnlyForTheFiveMisroutedSettings(){
        val direct=setOf(QuestCommand.Open.SOUND,QuestCommand.Open.ACCESSIBILITY,
            QuestCommand.Open.BATTERY,QuestCommand.Open.APPS,QuestCommand.Open.NOTIFICATIONS)
        assertEquals(direct,QuestCommand.Open.entries.filter(QuestControl::needsAndroidSettings).toSet())
        for(phrase in listOf("Open sound settings","Open accessibility settings","Open battery settings",
            "Open app settings","Open notification settings")){
            assertTrue(QuestControl.needsAndroidSettings(QuestCommand.parse(phrase) as QuestCommand.Open))
        }
    }

    @Test fun preserveInterruptAndMediaPaths(){
        for(text in listOf("Stop listening","Stop","Abort","Mute Rosie")){
            assertNotNull(AbortWords.command(text))
            assertTrue(VoiceTurnRouter.route(QuietTranscript(text,.98f,.01f),false,true,false) is VoiceTurn.Control)
        }
        for(phrase in listOf("Pause","Carry on","Subtitles","Japanese subtitles","Open audio tracks",
            "Change audio to English","Make Stremio 50% bigger","Open settings","Search YouTube for volume up")){
            assertNull(QuestCommand.parse(phrase))
        }
        assertTrue(QuestControl.readOnly(QuestCommand.Volume(LevelChange.Read)))
        assertTrue(QuestControl.readOnly(QuestCommand.Info.STORAGE))
        assertFalse(QuestControl.readOnly(QuestCommand.Open.BLUETOOTH))
        assertFalse(QuestControl.readOnly(QuestCommand.Volume(LevelChange.Mute(true))))
    }
}
