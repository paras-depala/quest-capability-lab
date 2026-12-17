package dev.quest.assistant

import org.junit.Assert.*
import org.junit.Test

class ContinuousVoiceTest {
    @Test fun gateReasonsAreIndependentOfControlConfidence(){
        val value=QuietTranscript("English subtitles",.94f,.05f)
        fun reason(s:String)=ContinuousVoice.rejection(value.copy(text=s),false,false,"",true)
        assertNull(reason("English subtitles"))
        assertEquals(ContinuousVoice.Rejection.LENGTH,reason("English subtitles ".repeat(40)))
        assertEquals(ContinuousVoice.Rejection.DECISION,reason("I approve"))
        assertEquals(ContinuousVoice.Rejection.ABORT,reason("Stop listening"))
        assertEquals(ContinuousVoice.Rejection.ECHO,ContinuousVoice.rejection(value,false,false,"English subtitles",true))
        assertEquals(ContinuousVoice.Rejection.METRICS,ContinuousVoice.rejection(value.copy(confidence=1.01f),false,false,""))
        assertNull(ContinuousVoice.rejection(value.copy(confidence=.45f),true,false,"",true))
        assertEquals(ContinuousVoice.Rejection.SCORE,ContinuousVoice.rejection(value.copy(confidence=.44f),true,false,"",true))
    }
    @Test fun sharedPlayerCommandsAndRecovery(){
        for(s in listOf("Rosie, pause","Could you pause the video?","Pause that please","pause pause"))
            assertEquals(PlaybackControl.PAUSE,MediaConversation.control(s))
        for(s in listOf("Carry on","Resume playback","please unpause it"))
            assertEquals(PlaybackControl.RESUME,MediaConversation.control(s))
        for(s in listOf("don't pause","why did it pause","he said pause","“Pause”","pause then buy","pause and resume"))
            assertNull(MediaConversation.control(s))
        assertTrue((MediaConversation.parse("go back") as MediaConversation.Pick).back)
        assertEquals(MediaConversation.Seek(-30),MediaConversation.parse("Go back 30 seconds"))
        assertEquals(1,(MediaConversation.parse("Could you play the second one instead?") as MediaConversation.Pick).index)
        assertTrue(MediaConversation.parse("Go back and search for Chinese dragons") is MediaConversation.Search)
        assertNull(MediaConversation.choose(listOf("same","same"),MediaConversation.Pick(1)))
        assertNull(MediaConversation.proposal("do not freeze the video"))
        assertEquals("pause",MediaConversation.proposal("freeze the video")?.first)
    }
    @Test fun localExcerptUsesOnlyUniqueResult(){
        val titles=listOf("Green dragons over land","Green dragons over water")
        val excerpt=MediaConversation.testTitlePick(titles,1)
        assertEquals("over water",excerpt?.title)
        assertEquals(1,MediaConversation.choose(titles,requireNotNull(excerpt)))
        assertNull(MediaConversation.testTitlePick(titles+titles,1))
        assertNull(MediaConversation.testTitlePick(titles,4))
        assertNull(MediaConversation.testTitlePick(listOf("One","Two"),1))
    }
    @Test fun restoreOnlyIdentifiableVideo(){
        val items=listOf("One" to "Creator","Two" to "Other")
        val second=MediaConversation.Pick(1)
        assertEquals(0,MediaConversation.restore(items,items.reversed(),second))
        assertNull(MediaConversation.restore(items,listOf("Two" to "Imposter"),second))
        assertNull(MediaConversation.restore(items,items+items,second))
        assertNull(MediaConversation.restore(listOf("Short" to ""),listOf("Other" to "","Short" to ""),MediaConversation.Pick(0)))
    }
    @Test fun questPrimaryTextWinsOverPaneAndWatchNext(){
        val nodes=listOf(YouTubeUi.Node(id="engagement_panel_top_level_container",collection=true),
            YouTubeUi.Node(parent=0,id="video_title",labels=listOf("Current","Details")),
            YouTubeUi.Node(parent=0,id="panel2_content_section_list",collection=true),
            YouTubeUi.Node(parent=2,id="video_title",labels=listOf("Next")))
        assertTrue(YouTubeUi(nodes).hasSelectedTitle("Current"))
        assertFalse(YouTubeUi(nodes).samePlayer("Details"))
        assertFalse(YouTubeUi(nodes).hasSelectedTitle("Next"))
    }
    @Test fun sidebarCannotProvePlayback(){
        val nodes=listOf(YouTubeUi.Node(id="engagement_panel_top_level_container",collection=true),
            YouTubeUi.Node(parent=0,id="video_title",labels=listOf("Current")),
            YouTubeUi.Node(parent=0,collection=true),YouTubeUi.Node(parent=2,id="video_title",labels=listOf("Next")))
        assertFalse(YouTubeUi(nodes).hasSelectedTitle("Next"))
        assertFalse(YouTubeUi(nodes).samePlayer("Next"))
        assertTrue(YouTubeUi(nodes).hasSelectedTitle("Current"))
    }
    @Test fun switchingFromAnActiveVideoStaysLocal(){
        for(text in listOf("Switch to the first","change to the first result","Go back and play the 1st one",
            "Can you pick video number one?","Put on the first video instead"))
            assertEquals(text,MediaConversation.Pick(0),MediaConversation.parse(text))
        assertEquals(MediaConversation.Pick(9),MediaConversation.parse("play result number ten"))
        assertNull(MediaConversation.parse("play one"))
        assertEquals(MediaConversation.Pick(title="dragons"),MediaConversation.parse("switch to the one with dragons in the title"))
        for(text in listOf("no pause","why switch to the first","don't switch to the first","switch to 11"))
            assertNull(MediaConversation.parse(text))
    }
    @Test fun boundedRecoveryKeepsOnlyScopedFastPaths(){
        val carry=QuietTranscript("Carry on",.67f,.1f)
        assertTrue(ContinuousVoice.finishEarly(carry,true))
        assertFalse(ContinuousVoice.finishEarly(carry,false))
        assertFalse(ContinuousVoice.finishEarly(heard("Approve"),true))
        assertFalse(ContinuousVoice.finishEarly(heard("do not resume"),true))
        assertTrue(ContinuousVoice.finishEarly(QuietTranscript("search YouTube for dragons",.76f,.22f),false))
        assertFalse(ContinuousVoice.finishEarly(QuietTranscript("play the second one",.76f,.22f),false))
        assertTrue(ContinuousVoice.recoveryBudget(1800,false,true))
        assertFalse(ContinuousVoice.recoveryBudget(1800,true,true))
        assertFalse(ContinuousVoice.recoveryBudget(5300,false,true))
        assertFalse(ContinuousVoice.recoveryBudget(12000,false,false))
    }
    @Test fun shortSpeechCannotBecomeAnUnrelatedAction(){
        assertTrue(ContinuousVoice.briefAllowed(heard("pause"),false))
        assertTrue(ContinuousVoice.briefAllowed(heard("carry on"),true))
        for(text in listOf("approve","go back","what time is it","search for cats","resume"))
            assertFalse(ContinuousVoice.briefAllowed(heard(text),false))
        assertFalse(ContinuousVoice.briefAllowed(QuietTranscript("Pause",.6f,.1f),false))
    }
    private fun heard(text:String)=QuietTranscript(text,.95f,.07f)
    @Test fun shortStremioControlsSurviveEitherScoreWithoutAPauseReceipt(){
        for(text in listOf("Pause","Carry on","Resume","Go back","Close subtitles")){
            val voice=heard(text)
            assertTrue(text,ContinuousVoice.briefAllowed(voice,false,true))
            assertTrue(text,ContinuousVoice.briefAllowed(voice.copy(confidence=.45f),false,true))
            assertFalse(text,ContinuousVoice.briefAllowed(voice.copy(confidence=.44f),false,true))
        }
        assertFalse(ContinuousVoice.briefAllowed(heard("Resume"),false,false))
        assertFalse(ContinuousVoice.briefAllowed(heard("Carry on").copy(noSpeech=.36f),false,true))
        for(text in listOf("Do not resume","Select the second one","Approve","Japanese audio"))
            assertFalse(text,ContinuousVoice.briefAllowed(heard(text),false,true))
    }
    @Test fun interruptionKeepsPlayerOwnershipAtBothConfidenceLevels(){
        val player=PlaybackTarget(MediaApp.STREMIO,"com.stremio.twod",12)
        val turns=ContinuousVoice.TurnPlayers(player)
        val youtube=PlaybackTarget(MediaApp.YOUTUBE,MediaApp.YOUTUBE.packages.first(),12)
        for(text in listOf("Go back","Close subtitles","Japanese audio","Carry on","Pause")){
            val local=QuietTranscript(text,.45f,.35f)
            assertNotNull(text,ContinuousVoice.localPlayer(local))
            assertNull(text,ContinuousVoice.localPlayer(local.copy(confidence=.449f)))
            assertNull(text,ContinuousVoice.localPlayer(local.copy(noSpeech=.351f)))
            for(voice in listOf(local,heard(text))){
                assertFalse(text,turns.stale(voice,player))
                assertTrue(text,turns.stale(voice,player.copy(windowId=13)))
                assertTrue(text,turns.stale(voice,youtube))
                assertTrue(text,turns.stale(voice,null))
            }
        }
        for(text in listOf("play the next episode","Freeze the video","Play the second one",
            "Search for cats","Close Stremio and search YouTube for cats","Rewind ten seconds"))
            assertTrue(text,turns.stale(heard(text),youtube))
        assertTrue(turns.stale(heard("English"),youtube){it=="English"})
        for(text in listOf("Stop","Rosie, stop listening","I approve","Deny","Status","Switch to work",
            "Search YouTube for cats","What is two plus two?"))
            assertFalse(text,turns.stale(heard(text),youtube))
        assertFalse(ContinuousVoice.accept(QuietTranscript("Go back",.45f,.1f),true,false,"Please go back.",true))
        assertFalse(ContinuousVoice.accept(heard("Go back"),true,false,"Please go back.",true))
    }
    @Test fun continuousTurnsUseTheirOwnWindowEvenAfterALongIdleRecorder(){
        val parent=PlaybackTarget(MediaApp.STREMIO,"com.stremio.twod",12)
        val sheet=parent.copy(windowId=13)
        val turns=ContinuousVoice.TurnPlayers(parent)
        val close=QuietTranscript("Close subtitles",.45f,.1f)
        turns.queue(1,parent)
        turns.queue(2,sheet)
        turns.select(1)
        assertTrue(turns.stale(close,sheet))
        turns.select(2)
        assertFalse(turns.stale(close,sheet))
        assertTrue(ContinuousVoice.localScope(turns.target,sheet,null))
        assertFalse(ContinuousVoice.localScope(turns.target,parent,null))
        turns.queue(3,null)
        turns.select(3)
        assertTrue(turns.stale(heard("Pause"),parent))
        assertFalse(turns.stale(heard("Status"),parent))
        turns.select(99)
        assertTrue(turns.stale(close,null))
        assertFalse(turns.stale(heard("Stop listening"),null))
    }
    @Test fun pausedWindowRecoversOnlyExactResumeAndRejectsOtherSpeech(){
        for(text in listOf("Resume","Résumé.","Please resume playback","Rosie, resume the video","Continue playing")){
            assertTrue(ContinuousVoice.resumeMatch(QuietTranscript(text,.68f,.17f)))
            assertEquals(heard(text),ContinuousVoice.recoverPaused(heard("..."),heard(text)))
        }
        for(text in listOf("Do not resume","I updated my resume","Resume the download","Skip","Close YouTube","Approve","Play again")){
            assertFalse(ContinuousVoice.resumeMatch(heard(text)))
            assertNull(ContinuousVoice.recoverPaused(null,heard(text)))
        }
        assertNull(ContinuousVoice.recoverPaused(null,QuietTranscript("Resume",.7f,.15f)))
        assertFalse(ContinuousVoice.resumeMatch(QuietTranscript("Resume",.96f,.65f)))
        assertFalse(ContinuousVoice.resumeMatch(QuietTranscript("Resume",Float.NaN,.1f)))
        assertEquals(heard("Pause"),ContinuousVoice.recoverPaused(heard("Pause"),heard("Resume")))
        assertNull(ContinuousVoice.recover(null,heard("Resume")))
    }
    @Test fun noWakeNoIdleExpiryAndImmediateOff(){
        val w=BackgroundVoiceWindow(100,true)
        val later=8*60*60*1000L
        assertTrue(w.awake(later))
        assertFalse(w.expired(later))
        assertEquals(BackgroundVoiceWindow.Command.NEXT_EPISODE,w.accept(heard("play the next episode"),later,false))
        assertEquals(BackgroundVoiceWindow.Command.STOP,w.accept(heard("Stop"),later,true))
        assertTrue(w.awake(later+100000L))
        assertEquals(BackgroundVoiceWindow.Command.OFF,w.accept(heard("Rosie, stop listening"),later,true))
        assertFalse(w.awake(later+1))
    }
    @Test fun mediaEchoAndLowConfidenceNeverBecomeChat(){
        fun keep(s:String)=ContinuousVoice.accept(heard(s),true,false,"")
        assertFalse(keep("Thanks for watching"))
        assertFalse(keep("They went into town on Tuesday."))
        assertFalse(keep("He told me to play the next episode."))
        assertFalse(keep("Approve"))
        assertFalse(ContinuousVoice.accept(QuietTranscript("Play the next episode",.59f,.4f),true,false,""))
        assertFalse(ContinuousVoice.accept(heard("search youtube for dragons"),true,false,"You can search YouTube for dragons."))
        assertTrue(keep("Play Invincible season 1 episode 2 on Stremio 2D"))
        assertTrue(keep("It's buffering"))
        assertTrue(keep("Go back and search for an artist"))
        assertTrue(ContinuousVoice.accept(heard("What is a nebula?"),false,false,""))
        assertFalse(ContinuousVoice.accept(heard("Stop listening"),false,false,""))
        val tools=DeviceTools.definitions(true,true,true,true).toString()
        assertTrue(tools.contains(YouTubeTool.NAME))
        assertFalse(tools.contains("force_stop_app"))
        assertFalse(tools.contains("open_app_settings"))
    }
    @Test fun silentRetryNeverUpgradesAnUnclearTurnToPlaybackOrClose(){
        val filler=heard("Thank you")
        val clear=heard("Search YouTube for weather")
        assertTrue(ContinuousVoice.needsSearchRetry(null))
        assertTrue(ContinuousVoice.needsSearchRetry(filler))
        assertEquals(clear,ContinuousVoice.recover(filler,clear))
        assertEquals(filler,ContinuousVoice.recover(filler,heard("Close Stremio and search YouTube for weather")))
        assertNull(ContinuousVoice.recover(null,heard("Play a video on YouTube")))
        assertEquals(clear,ContinuousVoice.recover(clear,heard("Search YouTube for something else")))
        assertEquals("stop",ContinuousVoice.kind(ContinuousVoice.recover(null,heard("Stop listening"))))
    }
    @Test fun understandableSearchUsesTheFirstTranscript(){
        val words="Search YouTube for Markiplier"
        val value=QuietTranscript(words,.54f,.51f)
        assertTrue(ContinuousVoice.accept(value,true,false,""))
        assertTrue(VoiceTurnRouter.route(value,false,false,true) is VoiceTurn.Media)
        assertTrue(ContinuousVoice.accept(value.copy(text="Go back and search for Markiplier"),true,false,""))
        assertFalse(ContinuousVoice.accept(value.copy(text="Close Stremio and search YouTube for Markiplier"),true,false,""))
        assertFalse(ContinuousVoice.accept(value.copy(text="Play Overlord season 1 episode 1"),true,false,""))
        assertFalse(ContinuousVoice.accept(value.copy(text="Select the first video"),true,false,""))
        assertFalse(ContinuousVoice.accept(value.copy(noSpeech=.95f),false,false,""))
        assertFalse(ContinuousVoice.accept(value,true,false,words))
        assertFalse(MediaConversation.searchOnly("Search YouTube for a video and then open settings"))
    }
    @Test fun scopedCompoundAndFollowUpCommands(){
        assertEquals(MediaConversation.Search("chinese dragons",true),
            MediaConversation.parse("Close Stremio and search YouTube for Chinese dragons."))
        assertEquals(MediaConversation.Search("markiplier",contextual=true),
            MediaConversation.parse("Go back and search for Markiplier"))
        assertEquals(MediaConversation.Search("markiplier",contextual=true),
            MediaConversation.parse("Go back and search for Markiplier. Go back and search for Markiplier."))
        assertNull(MediaConversation.parse("Go back and search for sports. Go back and search for news."))
        assertEquals(MediaConversation.Pick(0),MediaConversation.parse("Select the first video"))
        assertEquals(MediaConversation.Pick(title="lunar landing"),MediaConversation.parse("The one with lunar landing in the title"))
        assertNull(MediaConversation.parse("Don't close Stremio and search YouTube for dragons"))
        assertNull(MediaConversation.parse("Close Stremio and search for dragons"))
        assertNull(MediaConversation.parse("Search YouTube for dragons and then open settings"))
        assertEquals(MediaConversation.Seek(-30),MediaConversation.parse("Go back thirty seconds."))
        assertNull(MediaConversation.parse("Skip forward 99 minutes"))
        assertEquals(MediaConversation.Faster(),MediaConversation.parse("It's buffering, find a higher speed link which works faster"))
        assertEquals(MediaConversation.Faster(),MediaConversation.parse("It's still buffering"))
        assertEquals(MediaConversation.Faster(1080),MediaConversation.parse("Drop to 1080p"))
    }
    @Test fun questShortsAreOnlySelectableInTheRealResultsGrid(){
        val grid=YouTubeUi.Node(collection=true,id="results_recycler_view")
        val heading=YouTubeUi.Node(id="search_input_field",labels=listOf("green dragons"),editable=true)
        val short=YouTubeUi.Node(parent=2,clickable=true,labels=listOf("The Green Dragon, 4.6 thousand views - Play short"))
        val rows=listOf(grid,heading,YouTubeUi.Node(parent=0),short,
            short.copy(labels=listOf("Sponsored Green Dragon, 4.6 thousand views - Play short")),
            short.copy(parent=null),short.copy(labels=listOf("Green Dragon - Play short")))
        assertEquals(3,YouTubeUi(rows).grid().single().card)
        assertTrue(YouTubeUi(rows).searchMatches("green dragons"))
        assertFalse(YouTubeUi(rows).searchMatches("red dragons"))
        assertFalse(YouTubeUi(rows).searchMatches("dragon"))
    }
    @Test fun ambiguousAndMissingTitlesNeverClick(){
        val titles=listOf("Space travel","Space station","Ocean")
        assertNull(MediaConversation.choose(titles,MediaConversation.Pick(title="space")))
        assertNull(MediaConversation.choose(titles,MediaConversation.Pick(3)))
        assertEquals(1,MediaConversation.choose(titles,MediaConversation.Pick(title="station")))
    }
    @Test fun excludeTriedStreamsDropQualityAndBreakTiesBySize(){
        fun option(id:String,res:Int,seeds:Int,bytes:Long=9000)=StreamRecovery.Option(id,StremioEpisodeRules.StreamRank(seeds,res),bytes)
        val candidates=listOf(option("original",2160,300),option("other",2160,500),
            option("a",1080,30),option("b",1080,90),option("c",1080,90,2000),option("d",720,91))
        assertEquals(4,StreamRecovery(setOf("original"),2160).select(candidates))
        assertEquals(5,StreamRecovery(setOf("original","c"),1080).select(candidates))
        assertEquals(3,StreamRecovery(setOf("original","c"),1080,1080).select(candidates))
        assertNull(StreamRecovery(setOf("original"),2160).select(candidates.take(1)))
        assertEquals(1_500_000_000L,StreamRecovery.bytes("1.5 GB"))
        assertNull(StreamRecovery.bytes("1080p 80 seeders"))
    }
    @Test fun waitForTheAdEvenWhenTitleAndPauseArePresent(){
        val title=YouTubeUi.Node(labels=listOf("Example title"),id="video_title")
        val pause=YouTubeUi.Node(labels=listOf("Pause video"),clickable=true)
        val ad=YouTubeUi(listOf(title,pause,YouTubeUi.Node(labels=listOf("Ad 1 of 2"))))
        assertTrue(ad.adVisible())
        assertFalse(ad.hasSelectedTitle("Example title"))
        assertFalse(ad.canRevealPlayer(30000,false))
        assertTrue(YouTubeUi(listOf(title,pause)).hasSelectedTitle("Example title"))
    }
    @Test fun subtitleFreeClockRequiresSeparateIdentityEvidence(){
        val labels=listOf("00:10","24:00","Audio Tracks","Playback Speed")
        assertNull(StremioPlayer.clock(labels))
        assertEquals(StremioPlayer.Clock(10,1440),StremioPlayer.clock(labels,true))
        assertNull(StremioPlayer.clock(labels.dropLast(1),true))
        assertNull(StremioPlayer.clock(labels+"02:40",true))
    }
    @Test fun onlySeekOnAClockConsistentRange(){
        val clock=StremioPlayer.Clock(120,600)
        assertNull(StremioPlayer.slider(0f,100f,90f,clock,90))
        assertNull(StremioPlayer.slider(0f,0f,0f,clock,90))
        assertEquals(15f,requireNotNull(StremioPlayer.slider(0f,100f,20f,clock,90)),.001f)
    }
}
