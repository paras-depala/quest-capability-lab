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
    @Test fun compactAudioDialogIsBoundToOneHeadingAndTrackGroup(){
        val compact=listOf(PlayerNode(),PlayerNode(text="Audio Tracks",parent=0),PlayerNode(parent=0),
            PlayerNode(parent=2,click=true),PlayerNode(parent=3,text="English (Stereo)"),
            PlayerNode(parent=2,click=true),PlayerNode(parent=5,text="Japanese (Stereo)"))
        val v=PlayerView(compact)
        assertEquals(TrackKind.AUDIO,v.sheet)
        assertEquals(2,v.languages.size)
        assertNull(PlayerView(compact+PlayerNode(text="Playback Speed")).sheet)
        assertNull(PlayerView(compact+PlayerNode(text="Delete")).sheet)
        assertNull(PlayerView(compact.take(3)).sheet)
        val current=PlayerPlan(requireNotNull(command("Current audio")),true,true)
        assertEquals(MediaEvidence.UNVERIFIED,(current.advance(v,0) as PlayerEffect.End).evidence)
        val list=PlayerPlan(requireNotNull(command("What audio tracks are available?")),true,true)
        assertEquals(MediaEvidence.OPTIONS,(list.advance(v,0) as PlayerEffect.End).evidence)
    }
    @Test fun oneLanguageAndTwoUnmarkedSourcesCannotProveSelection(){
        val v=PlayerView(listOf(PlayerNode(text="Drag handle"),PlayerNode(text="Subtitles"),
            PlayerNode(click=true),PlayerNode(text="English",parent=2),
            PlayerNode(click=true),PlayerNode(text="Signs Songs",parent=4),PlayerNode(text="SSA",parent=4),
            PlayerNode(click=true),PlayerNode(text="English",parent=7),PlayerNode(text="SSA",parent=7)))
        assertEquals(1,v.languages.size)
        assertNull(v.activeSource(true))
        for(text in listOf("English subtitles","Turn subtitles off","French subtitles")){
            val p=PlayerPlan(requireNotNull(command(text)),true,true)
            assertEquals(MediaEvidence.UNVERIFIED,(p.advance(v,0) as PlayerEffect.End).evidence)
        }
    }
    @Test fun noPauseProofWhileAudioKeepsPlaying(){
        val p=PlayerPlan(PlayerCommand(PlayerOp.PAUSE),true,true)
        p.advance(video(1),0,true)
        assertEquals(PlayerEffect.Click(6),p.advance(video(2),850,true))
        p.advance(video(2),1300,true)
        assertEquals(PlayerEffect.Wait,p.advance(video(2),3100,true))
        assertEquals(MediaEvidence.PAUSED,(p.advance(video(2),3400,false) as PlayerEffect.End).evidence)
    }
    @Test fun listMotionAndMenuReturnRequireNewEvidence(){
        fun menu(a:String,b:String)=PlayerView(listOf(PlayerNode(text="Drag handle"),PlayerNode(text="Subtitles"),
            PlayerNode(down=true,up=true),PlayerNode(parent=2,click=true),PlayerNode(parent=3,text=a),
            PlayerNode(parent=2,click=true),PlayerNode(parent=5,text=b)))
        val first=menu("English","French")
        val next=menu("French","Spanish")
        val down=PlayerPlan(requireNotNull(command("Scroll down")),true,true)
        assertEquals(PlayerEffect.Scroll(2,true),down.advance(first,0))
        assertEquals(PlayerEffect.Wait,down.advance(first,500))
        assertEquals(MediaEvidence.MOVED,(down.advance(next,1000) as PlayerEffect.End).evidence)
        val back=PlayerPlan(requireNotNull(command("Back to the video")),true,true)
        assertEquals(PlayerEffect.Back,back.advance(first,0))
        assertEquals(PlayerEffect.Wait,back.advance(first,500))
        assertEquals(MediaEvidence.MENU,(back.advance(video(2),800) as PlayerEffect.End).evidence)
        val list=PlayerPlan(requireNotNull(command("What subtitle languages are available?")),true,true)
        assertEquals(MediaEvidence.OPTIONS,(list.advance(first,0) as PlayerEffect.End).evidence)
    }
    @Test fun compactPickerRequiresTheWholeDialog(){
        val body=listOf(PlayerNode(),PlayerNode(text="Subtitles",parent=0),PlayerNode(parent=0),
            PlayerNode(parent=2,click=true),PlayerNode(text="English",parent=3),
            PlayerNode(parent=2,click=true),PlayerNode(text="Japanese",parent=5),PlayerNode(parent=0),
            PlayerNode(parent=7,click=true),PlayerNode(parent=8,text="English (full)"),PlayerNode(parent=8,text="SSA"))
        val panel=body+List(6){PlayerNode(parent=0,click=true)}
        assertNull(PlayerView(body).sheet)
        val v=PlayerView(panel)
        assertEquals(TrackKind.SUBS,v.sheet)
        assertEquals(2,v.languages.size)
        assertNull(v.activeSource(true))
        assertNull(PlayerView(panel+PlayerNode(text="Playback speed")).sheet)
        assertNull(PlayerView(panel+PlayerNode(text="Confirm",click=true)).sheet)
        val pick=PlayerCommand(PlayerOp.PICK,index=1,choices=v.options)
        val changed=PlayerView(panel.map{if(it.text=="Japanese")it.copy(text="French") else it})
        val stale=PlayerPlan(pick,true,true)
        assertEquals(MediaEvidence.UNVERIFIED,(stale.advance(changed,0) as PlayerEffect.End).evidence)
        assertEquals(PlayerEffect.Click(5),PlayerPlan(pick,true,true).advance(v,0))
    }
    private val movie=StremioSeries("tt0000001","Fixture Film",emptyList(),1968)
    private fun film(second:Int, extra:Boolean=false):PlayerView{
        val nodes=listOf(PlayerNode(width=500,height=495),PlayerNode(text="Fixture Film"),
            PlayerNode(text="0:0$second"),PlayerNode(text="22:00"),PlayerNode(text="Subtitles"),
            PlayerNode(text="Audio Tracks"),PlayerNode(text="Playback Speed"),PlayerNode(parent=0),
            PlayerNode(parent=7,click=true,width=163,height=163))
        return PlayerView(if(extra)nodes+listOf(PlayerNode(parent=0),nodes.last().copy(parent=9)) else nodes)
    }
    @Test fun solitaryMovieActionRequiresIdentityVersionAndMotion(){
        val v=film(1)
        assertNull(v.transport())
        assertNull(v.transport(movie.copy(title="Wrong")))
        assertNull(film(1,true).transport(movie))
        val pause=PlayerCommand(PlayerOp.PAUSE)
        val p=PlayerPlan(pause,true,true,movie)
        assertEquals(PlayerEffect.Wait,p.advance(v,0,true))
        assertEquals(PlayerEffect.Click(8),p.advance(film(2),900,true))
        assertEquals(PlayerEffect.Wait,p.advance(film(2),1400,false))
        assertEquals(MediaEvidence.PAUSED,(p.advance(film(2),3100,false) as PlayerEffect.End).evidence)
        assertEquals(MediaEvidence.UNVERIFIED,(PlayerPlan(pause,true,false,movie).advance(v,0) as PlayerEffect.End).evidence)
        val resume=PlayerPlan(PlayerCommand(PlayerOp.RESUME),true,true,movie,true)
        resume.advance(v,0)
        assertEquals(PlayerEffect.Click(8),resume.advance(v,1800))
        assertEquals(PlayerEffect.Wait,resume.advance(v,2300))
        assertEquals(MediaEvidence.RESUMED,(resume.advance(film(2),3000,true) as PlayerEffect.End).evidence)
        val episodes=PlayerPlan(PlayerCommand(PlayerOp.EPISODES),true,true,movie)
        assertEquals(MediaEvidence.UNVERIFIED,(episodes.advance(v,0) as PlayerEffect.End).evidence)
    }
    @Test fun onlyReadOnlyDestinationMayOmitAnInertDescription(){
        val description="A character learns why a distant town asks everyone to register for a competition each year."
        assertTrue(PlayerView.inertDescription(description,true,false))
        assertFalse(PlayerView.inertDescription(description,false,false))
        assertFalse(PlayerView.inertDescription(description,true,true))
        assertFalse(PlayerView.inertDescription("Register",true,false))
        assertFalse(PlayerView.inertDescription("$description Sign in",true,false))
    }
    @Test fun episodeDestinationDispatchesOnceAndNeedsBothMarkers(){
        val s=movie.copy(movieYear=null)
        val p=PlayerPlan(PlayerCommand(PlayerOp.EPISODES),true,true,s)
        assertEquals(PlayerEffect.Destination,p.advance(film(1),0))
        assertEquals(PlayerEffect.Wait,p.advance(film(1),600))
        assertEquals(PlayerEffect.Wait,p.advance(PlayerView(listOf(PlayerNode("Season 1"))),900))
        val after=PlayerView(listOf(PlayerNode(s.title),PlayerNode("Season 1")))
        assertEquals(MediaEvidence.MENU,(p.advance(after,1300) as PlayerEffect.End).evidence)
    }
    @Test fun stoppedAndCompletedPlansCannotDispatchAgain(){
        val p=PlayerPlan(PlayerCommand(PlayerOp.PAUSE),true,true)
        p.advance(video(1),0)
        p.stop()
        assertEquals(PlayerEffect.Wait,p.advance(video(2),800))
        val after=PlayerPlan(PlayerCommand(PlayerOp.PAUSE),true,true)
        after.advance(video(1),0)
        assertEquals(PlayerEffect.Click(6),after.advance(video(2),850))
        after.stop()
        assertEquals(PlayerEffect.Wait,after.advance(video(3),1600))
        val show=PlayerPlan(PlayerCommand(PlayerOp.SHOW),true,true)
        assertTrue(show.advance(video(1),0) is PlayerEffect.End)
        assertEquals(PlayerEffect.Wait,show.advance(PlayerView(listOf(PlayerNode())),500))
    }
    @Test fun foreignEpisodeAndMovedMenuAreRejected(){
        val episode=StremioEpisode(EpisodeNumber(1,1),"Pilot")
        val id=PlayerIdentity(StremioSeries("tt0000001","Fixture",listOf(episode)),episode)
        val correct=PlayerView(video(1).nodes+PlayerNode("Fixture S1E1 Pilot"))
        val wrong=PlayerView(video(1).nodes+PlayerNode("Fixture S1E2 Pilot"))
        assertTrue(correct.matches(id))
        assertFalse(wrong.matches(id))
        assertFalse(correct.compatible(wrong))
        assertTrue(video(1).compatible(video(2)))
    }
    @Test fun restoreNeedsKnownOriginalAndUniqueChoices(){
        val entries=listOf(PlayerNode("Drag handle"),PlayerNode("Subtitles"),PlayerNode(),
            PlayerNode("English",2,true),PlayerNode("French",2,true))
        val en=PlayerView(entries+listOf(PlayerNode("English",click=true),PlayerNode("Delay")))
        val fr=PlayerView(entries+listOf(PlayerNode("French",click=true),PlayerNode("Delay")))
        fun test()=PlayerPlan(requireNotNull(command("French subtitles")).copy(testPrior="en"),true,true)
        for(v in listOf(fr,PlayerView(entries),PlayerView(en.nodes+PlayerNode("French",2,true)))){
            assertEquals(MediaEvidence.UNVERIFIED,(test().advance(v,0) as PlayerEffect.End).evidence)
        }
        val change=test()
        assertEquals(PlayerEffect.Click(4),change.advance(en,0))
        assertEquals(MediaEvidence.TRACK,(change.advance(fr,800) as PlayerEffect.End).evidence)
    }
    @Test fun compoundRequestChecksBothMenusBeforeMutation(){
        val plan=PlayerPlan(requireNotNull(command("Japanese audio with English subtitles")),true,true)
        val overlay=PlayerView(video(1).nodes.map{it.copy(click=it.text in setOf("Subtitles","Audio Tracks"))})
        val audio=PlayerView(listOf(PlayerNode("Drag handle"),PlayerNode("Audio Tracks"),PlayerNode("Japanese",click=true)))
        val subs=PlayerView(listOf(PlayerNode("Drag handle"),PlayerNode("Subtitles"),PlayerNode("French",click=true)))
        assertEquals(PlayerEffect.Click(3),plan.advance(overlay,0))
        assertEquals(PlayerEffect.Back,plan.advance(audio,500))
        assertEquals(PlayerEffect.Click(2),plan.advance(overlay,1100))
        assertEquals(MediaEvidence.UNVERIFIED,(plan.advance(subs,1800) as PlayerEffect.End).evidence)
    }
    @Test fun formatOnlyIsAnOptionButNeverALanguage(){
        val v=PlayerView(listOf(PlayerNode(),PlayerNode("Audio Tracks",0),PlayerNode(parent=0),
            PlayerNode(parent=2,click=true),PlayerNode("5.1 Surround Sound (AAC)",3)))
        assertEquals(TrackKind.AUDIO,v.sheet)
        assertTrue(v.options.isEmpty())
        fun run(t:String)=PlayerPlan(requireNotNull(command(t)),true,true).advance(v,0) as PlayerEffect.End
        assertEquals(MediaEvidence.OPTIONS,run("What audio tracks are available?").evidence)
        assertEquals(MediaEvidence.UNVERIFIED,run("English audio").evidence)
        assertEquals(MediaEvidence.UNVERIFIED,run("Current audio").evidence)
        assertNull(PlayerView(v.nodes.dropLast(1)+PlayerNode("Continue",3)).sheet)
    }
    @Test fun boardProofNeedsNavigationAndNeverSelectsTextInput(){
        val anchors=listOf("discover","library","home","settings")
        assertTrue(PlayerView.board(anchors))
        assertFalse(PlayerView.board(anchors.drop(1)))
        assertFalse(PlayerView.board(anchors+"playback speed"))
        val home=PlayerPlan(PlayerCommand(PlayerOp.HOME),true,true)
        assertEquals(PlayerEffect.Destination,home.advance(video(1),0))
        assertTrue(home.readingDestination)
        assertEquals(PlayerEffect.Wait,home.advance(PlayerView(listOf(PlayerNode(editable=true))),500))
        val after=PlayerView(anchors.map{PlayerNode(it)})
        assertEquals(MediaEvidence.MENU,(home.advance(after,1200) as PlayerEffect.End).evidence)
        assertEquals(PlayerEffect.Wait,home.advance(video(2),1500))
    }
    @Test fun explicitDisabledPickerAndNoAccidentalToggle(){
        val v=PlayerView(listOf(PlayerNode(),PlayerNode("Subtitles",0),PlayerNode(parent=0),
            PlayerNode("Japanese",2,true),PlayerNode("Subtitles disabled",0),PlayerNode("No track selected",0)))
        assertEquals(TrackKind.SUBS,v.sheet)
        assertTrue(v.disabled)
        val off=PlayerPlan(requireNotNull(command("Turn subtitles off")),true,true)
        assertEquals(MediaEvidence.TRACK,(off.advance(v,0) as PlayerEffect.End).evidence)
        val check=PlayerPlan(requireNotNull(command("French subtitles")).copy(testPrior="en"),true,true)
        assertEquals(MediaEvidence.UNVERIFIED,(check.advance(v,0) as PlayerEffect.End).evidence)
    }
    @Test fun orderedEpisodePagesExcludeNestedSeasons(){
        fun page(first:Int,title:String="Fixture")=PlayerView(listOf(PlayerNode("Fixture"),
            PlayerNode(up=true,down=true,width=500,height=725),
            PlayerNode(parent=1,down=true,width=500,height=83),PlayerNode("Season 1",2,true,width=100),
            PlayerNode("$first. Story",1,true,width=500),PlayerNode("${first+1}. Story",1,true,width=500)),title)
        assertEquals(1,page(1).scroll)
        assertNull(page(1,"Other").scroll)
        val p=PlayerPlan(PlayerCommand(PlayerOp.DOWN,episodeTitle="Fixture"),false,true)
        assertEquals(PlayerEffect.Scroll(1,true),p.advance(page(1),0))
        assertEquals(PlayerEffect.Wait,p.advance(page(1),400))
        assertEquals(MediaEvidence.MOVED,(p.advance(page(3),1100) as PlayerEffect.End).evidence)
        val up=PlayerPlan(PlayerCommand(PlayerOp.UP,episodeTitle="Fixture"),false,true)
        assertEquals(PlayerEffect.Scroll(1,false),up.advance(page(3),0))
        assertEquals(MediaEvidence.UNVERIFIED,(up.advance(page(5),500) as PlayerEffect.End).evidence)
    }
    @Test fun unmarkedChoiceTimesOutLocallyWithoutRepeatingTheClick(){
        val menu=PlayerView(listOf(PlayerNode("Drag handle"),PlayerNode("Subtitles"),
            PlayerNode("English",click=true),PlayerNode("Japanese",click=true)))
        val p=PlayerPlan(requireNotNull(command("Japanese subtitles")),true,true)
        assertEquals(PlayerEffect.Click(3),p.advance(menu,0))
        p.selectionAccepted(100)
        assertEquals(PlayerEffect.Wait,p.advance(menu,700))
        val outcome=p.advance(menu,2400) as PlayerEffect.End
        assertEquals(MediaEvidence.UNVERIFIED,outcome.evidence)
        assertEquals(PlayerEffect.Wait,p.advance(menu,3100))
        val verified=PlayerPlan(requireNotNull(command("Japanese subtitles")),true,true)
        verified.advance(menu,0)
        verified.selectionAccepted(100)
        val selected=PlayerView(menu.nodes.dropLast(1)+menu.nodes.last().copy(selected=true))
        assertEquals(MediaEvidence.TRACK,(verified.advance(selected,2400) as PlayerEffect.End).evidence)
    }
    @Test fun menuRetryCannotMutateOrEscalateSpeech(){
        fun transcript(text:String,c:Float)=QuietTranscript(text,c,.1f)
        val low=transcript("audio tracks",.62f)
        val clear=transcript("Audio tracks",.96f)
        assertTrue(ContinuousVoice.retryPicker(low))
        assertEquals(clear,ContinuousVoice.recoverPicker(low,clear))
        assertFalse(ContinuousVoice.retryPicker(transcript("Subtitles",.96f)))
        for(text in listOf("English audio","Go back","Turn subtitles off","Play","Main menu",
            "Buy a thing","Don't open audio tracks","Subtitles")){
            assertNull(ContinuousVoice.recoverPicker(low,transcript(text,.99f)))
        }
        assertNull(ContinuousVoice.recoverPicker(low,clear.copy(noSpeech=.6f)))
        assertNull(ContinuousVoice.recoverPicker(low,clear.copy(confidence=.70f)))
        assertFalse(ContinuousVoice.retryPicker(transcript("Don't open audio tracks",.66f)))
    }
    @Test fun preauthorizedTrackRetryPreservesIntentAndOwnership(){
        val low=QuietTranscript("English subtitles",.42f,.12f)
        fun mode(v:QuietTranscript)=ContinuousVoice.retryMode(v,true,32000,false,false,false)
        val pass=ContinuousVoice.Retry.LANGUAGE
        assertTrue(ContinuousVoice.retainPreview(low,false,true,32000))
        assertFalse(ContinuousVoice.retainPreview(low,false,false,32000))
        assertFalse(ContinuousVoice.retainPreview(low,false,true,64001))
        assertEquals(pass,mode(low))
        for(t in listOf("English","no audio","it subtitles","English audio with Japanese subtitles",
            "turn subtitles off","original audio","turn off English subtitles","buy an album")){
            assertNotEquals(pass,mode(low.copy(text=t)))
        }
        val good=low.copy(text="Switch subtitles to English",confidence=.92f)
        assertEquals(good,ContinuousVoice.resolveRetry(pass,low,good))
        for(t in listOf("Japanese subtitles","English audio","English forced subtitles","Main menu","Approve")){
            assertNull(ContinuousVoice.resolveRetry(pass,low,good.copy(text=t)))
        }
        assertNull(ContinuousVoice.resolveRetry(pass,low,good.copy(noSpeech=.4f)))
        assertNull(ContinuousVoice.resolveRetry(pass,low,good.copy(confidence=.75f)))
        val stop=good.copy(text="Stop listening")
        assertEquals(stop,ContinuousVoice.resolveRetry(pass,low,stop))
        val target=PlaybackTarget(MediaApp.STREMIO,"com.stremio.twod",10)
        val v=good.copy(text="Subtitles",recoveredTrack=command("Subtitles"))
        assertTrue(ContinuousVoice.recoveryInScope(v,target,target,null))
        assertFalse(ContinuousVoice.recoveryInScope(v,target,target,command("French subtitles")))
        assertFalse(ContinuousVoice.recoveryInScope(v,target,target.copy(windowId=11),null))
    }
    @Test fun lowerScoreIsOnlyForLocalPlayerSteps(){
        val t=QuietTranscript("Audio tracks",.45f,.2f)
        val target=PlaybackTarget(MediaApp.STREMIO,"com.stremio.twod",8)
        for(text in listOf("Audio tracks","Subtitles","English subtitles","Japanese audio","Pause","Carry on",
            "Go back","Scroll down","Show controls")){
            val input=t.copy(text=text)
            assertNotNull(ContinuousVoice.localPlayer(input))
            assertTrue(ContinuousVoice.accept(input,true,false,"",true))
            assertFalse(ContinuousVoice.accept(input,true,false,"",false))
            assertFalse(ContinuousVoice.accept(input,true,false,text,true))
            assertNull(ContinuousVoice.retryMode(input,true,32000,false,false,false))
            assertFalse(input.usableForControl())
        }
        assertTrue(ContinuousVoice.localScope(target,target,null))
        assertFalse(ContinuousVoice.localScope(target,target.copy(windowId=3),null))
        assertFalse(ContinuousVoice.localScope(target,target,command("French subtitles")))
        assertFalse(ContinuousVoice.localScope(null,null,null))
        assertTrue(ContinuousVoice.briefAllowed(t,false,true))
        assertFalse(ContinuousVoice.briefAllowed(t,false))
        assertFalse(ContinuousVoice.briefAllowed(t.copy(text="English subtitles"),false,true))
        assertNull(ContinuousVoice.localPlayer(t.copy(confidence=.44f)))
        assertNull(ContinuousVoice.localPlayer(t.copy(noSpeech=.36f)))
        for(text in listOf("Do not open subtitles","no audio","Approve","Next episode","Buy now",
            "Main menu","Close Stremio","Play a movie","Search YouTube for cats","Select the first one")){
            assertNull(ContinuousVoice.localPlayer(t.copy(text=text)))
        }
    }
    @Test fun dismissOnlyTheRequestedPlayerMenu(){
        for(text in listOf("Close subtitles","Dismiss the subtitle menu","Please hide this captions list")){
            assertEquals(PlayerCommand(PlayerOp.BACK,TrackKind.SUBS),command(text))
        }
        assertEquals(PlayerCommand(PlayerOp.BACK,TrackKind.AUDIO),command("Close audio tracks"))
        assertEquals(PlayerOp.SET,command("Turn off subtitles")?.op)
        for(text in listOf("Close Stremio","Don't close subtitles","Close subtitles and play",
            "Close audio","Switch to it","Switch to off","Choose original","English","Back and search for music")){
            assertNull(ContinuousVoice.localPlayer(QuietTranscript(text,.45f,.1f)))
        }
    }
    @Test fun proofRequiresDirectionAndStableIdentity(){
        val a=listOf("en","ja","it")
        assertTrue(PlayerView.moved(a,listOf("it","ar","fr"),true))
        assertFalse(PlayerView.moved(a,a,true))
        assertFalse(PlayerView.moved(a,listOf("it","ar","fr"),false))
        assertFalse(PlayerView.moved(a,listOf("ar","fr"),true))
    }
}
