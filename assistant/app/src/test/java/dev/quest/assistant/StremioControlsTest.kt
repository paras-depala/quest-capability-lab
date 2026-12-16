package dev.quest.assistant

import org.junit.Assert.*
import org.junit.Test

class StremioControlsTest {
    private fun command(t:String)=PlayerWords.parse(t)
    @Test fun routeOnlyWholeRequests(){
        assertEquals(PlayerOp.SHOW,command("Could you show the player menu?")?.op)
        assertEquals(PlayerOp.HOME,command("Go to Stremio's main menu")?.op)
        assertEquals(PlayerOp.DOWN,command("Scroll down")?.op)
        assertEquals(PlayerOp.RESUME,command("Play")?.op)
        for(t in listOf("Play Overlord season one episode two","Go back 30 seconds","Go back and search for cats",
            "Don't change subtitles","How do I change subtitles?","He said pause","“English subtitles”",
            "Rosie's voice in Japanese","Pause and buy coffee","Stop listening","Stop","Japanese audio and close Stremio")){
            assertNull(t,command(t))
        }
    }
    @Test fun languagesStayDistinct(){
        val p=requireNotNull(command("Japanese audio with English subtitles"))
        assertEquals("ja",p.track?.code)
        assertEquals("en",p.other?.code)
        assertEquals(TrackKind.AUDIO,command("Switch the voices to Japanese")?.kind)
        assertEquals("off",command("Turn captions off")?.track?.code)
        assertEquals(PlayerOp.ASK,command("Switch to English")?.op)
        assertEquals("ja",TrackSpec.read("Japanese (Stereo)")?.code)
        assertEquals("ja",TrackSpec.read("日本語")?.code)
        assertFalse(TrackSpec("en").matches("English commentary"))
        assertFalse(TrackSpec("es").matches("English"))
        assertNull(TrackSpec.read("French and English"))
    }
    @Test fun overlayAndModalAreDifferent(){
        val overlay=listOf(PlayerNode(text="0:02"),PlayerNode(text="22:00"),PlayerNode(text="Subtitles"),
            PlayerNode(text="Audio Tracks"),PlayerNode(text="Playback Speed"))
        assertTrue(PlayerView(overlay).overlay)
        assertFalse(PlayerView(overlay.drop(3)).overlay)
        val sheet=listOf(PlayerNode(text="Drag handle"),PlayerNode(text="Subtitles"),
            PlayerNode(down=true),PlayerNode(parent=2,click=true),PlayerNode(parent=3,text="English"),
            PlayerNode(click=true),PlayerNode(parent=5,text="English"),PlayerNode(parent=5,text="SSA"))
        val v=PlayerView(sheet)
        assertEquals(TrackKind.SUBS,v.sheet)
        assertEquals(1,v.languages.size)
        assertEquals(1,v.sources.size)
        assertFalse(v.sources.single().selected)
        assertFalse(PlayerView(sheet.drop(1)).overlay)
        assertFalse(PlayerView(listOf(PlayerNode(text="Play",click=true))).overlay)
    }
    private fun video(second:Int)=PlayerView(listOf(PlayerNode(text="0:0$second"),PlayerNode(text="22:00"),
        PlayerNode(text="Subtitles"),PlayerNode(text="Audio Tracks"),PlayerNode(text="Playback Speed"),
        PlayerNode(),PlayerNode(parent=5,click=true,width=162,height=162),PlayerNode(parent=5,click=true,width=81,height=81)))
    @Test fun movingClockBeforePauseThenNoSecondClick(){
        val p=PlayerPlan(PlayerCommand(PlayerOp.PAUSE),true,true)
        assertEquals(PlayerEffect.Wait,p.advance(video(1),0))
        assertEquals(PlayerEffect.Click(6),p.advance(video(2),800))
        assertEquals(PlayerEffect.Wait,p.advance(video(2),1200))
        assertEquals(MediaEvidence.PAUSED,(p.advance(video(2),3000) as PlayerEffect.End).evidence)
        val other=PlayerPlan(PlayerCommand(PlayerOp.PAUSE),true,false)
        assertEquals(MediaEvidence.UNVERIFIED,(other.advance(video(1),0) as PlayerEffect.End).evidence)
        val stalled=PlayerPlan(PlayerCommand(PlayerOp.RESUME),false,true)
        stalled.advance(video(1),0)
        assertEquals(PlayerEffect.Wait,stalled.advance(video(1),2400))
    }
    @Test fun confirmedPauseCanResumeAndMustAdvance(){
        val p=PlayerPlan(PlayerCommand(PlayerOp.RESUME),true,true,wasPaused=true)
        p.advance(video(1),0)
        assertEquals(PlayerEffect.Click(6),p.advance(video(1),1700))
        assertEquals(PlayerEffect.Wait,p.advance(video(1),2000))
        assertEquals(MediaEvidence.RESUMED,(p.advance(video(2),2700) as PlayerEffect.End).evidence)
    }
    @Test fun selectingDisplayedSourceAgainWouldDisableSubtitles(){
        val entries=listOf(PlayerNode(text="Drag handle"),PlayerNode(text="Subtitles"),PlayerNode(),
            PlayerNode(parent=2,click=true),PlayerNode(parent=3,text="English"),
            PlayerNode(parent=2,click=true),PlayerNode(parent=5,text="French"))
        val live=PlayerView(entries+listOf(PlayerNode(click=true),PlayerNode(parent=7,text="English"),
            PlayerNode(parent=7,text="SSA"),PlayerNode(text="Delay")))
        fun plan(code:String)=PlayerPlan(PlayerCommand(PlayerOp.SET,TrackKind.SUBS,TrackSpec(code)),true,true)
        assertEquals(MediaEvidence.TRACK,(plan("en").advance(live,0) as PlayerEffect.End).evidence)
        assertEquals(PlayerEffect.Click(5),plan("fr").advance(live,0))
        val off=plan("off")
        assertEquals(PlayerEffect.Click(7),off.advance(live,0))
        assertEquals(PlayerEffect.Wait,off.advance(live,500))
        val disabled=PlayerView(entries+PlayerNode(text="Subtitles disabled"))
        assertEquals(MediaEvidence.TRACK,(off.advance(disabled,1000) as PlayerEffect.End).evidence)
        assertEquals(TrackSpec("en"),off.applied)
    }
    @Test fun proofRequiresDirectionAndStableIdentity(){
        val a=listOf("en","ja","it")
        assertTrue(PlayerView.moved(a,listOf("it","ar","fr"),true))
        assertFalse(PlayerView.moved(a,a,true))
        assertFalse(PlayerView.moved(a,listOf("it","ar","fr"),false))
        assertFalse(PlayerView.moved(a,listOf("ar","fr"),true))
    }
}
