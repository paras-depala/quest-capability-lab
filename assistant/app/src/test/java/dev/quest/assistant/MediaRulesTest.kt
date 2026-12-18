package dev.quest.assistant
import org.junit.Assert.*
import org.junit.Test
class MediaRulesTest{
    @Test fun parsesExplicitMediaRequests(){
        val request=MediaRules.parse("Play a video about the solar system on YouTube")!!
        assertEquals(MediaApp.YOUTUBE,request.app)
        assertEquals("solar system",request.query);assertTrue(request.play);assertTrue(request.topic)
        assertEquals(MediaRequest(MediaApp.STREMIO,"Breaking Bad",true,false,EpisodeSelection.EarliestUnwatched),MediaRules.parse("Play Breaking Bad on Stremio"))
        assertEquals(MediaRequest(MediaApp.YOUTUBE,"solar system",false,false),MediaRules.parse("Search YouTube for solar system"))
    }
    @Test fun spokenStremioAliasesAreScopedToTheAppName(){
        val episode = MediaRules.parse("Play Example season 1 episode 6 in Stremio 2D")!!
        for (name in listOf("Stromio 2D", "Streamio two D", "Stremio 2 D")) {
            assertEquals(episode, MediaRules.parse("Play Example season one episode six in $name."))
            val search = MediaRules.parse("Search $name for Stromio Stories")!!
            assertEquals(MediaRequest(MediaApp.STREMIO, "Stromio Stories", false, false, stremio2DOnly = true), search)
            assertEquals(EpisodeSelection.Next, MediaRules.parse("Play the next episode on $name")?.episode)
        }
        assertEquals(MediaRules.parse("Play Example on Stremio"), MediaRules.parse("Play Example on Stromio"))
        assertEquals("Stromio", MediaRules.parse("Play Stromio on YouTube")?.query)
        assertNull(MediaRules.parse("Do not play Example on Stromio 2D"))
        assertNull(MediaRules.parse("Play Example then launch another app in Stromio 2D"))
        assertNull(MediaRules.parse("Play Example on Stromio Player"))
    }
    @Test fun everyStremioRequestIncludingImplicitFollowUpsUsesOnly2D(){
        for (text in listOf("Search Stremio for Overlord", "Find Overlord on Streamio",
            "Play Wistoria on Stremio", "Play Overlord S1E1", "Play the next episode",
            "Play next episode in Stremio", "Play Overlord S1E1 in Stremio 2D")) {
            val request = requireNotNull(MediaRules.parse(text)) { text }
            assertEquals(text, MediaApp.STREMIO, request.app)
            assertTrue(text, request.stremio2DOnly)
        }
        assertFalse(MediaRules.parse("Search Netflix for Stremio")!!.stremio2DOnly)
        assertFalse(MediaRules.parse("Play Stremio on YouTube")!!.stremio2DOnly)
    }
    @Test fun rejectsUnsupportedAndCompoundRequests(){
        assertNull(MediaRules.parse("Play a game in Settings"))
        assertNull(MediaRules.parse("Play foo then buy something on YouTube"))
        assertNull(MediaRules.parse("Do not play Breaking Bad on Stremio"))
        assertNull(MediaRules.parse("Play a on YouTube"))
    }
    @Test fun matchesTitleOrExplicitTopicOnly(){
        val exact=MediaRequest(MediaApp.STREMIO,"Breaking Bad",true,false)
        assertTrue(MediaRules.matches(exact,"Breaking Bad"))
        assertFalse(MediaRules.matches(exact,"Breaking Bad trailer"))
        val topic=MediaRequest(MediaApp.YOUTUBE,"solar system",true,true)
        assertTrue(MediaRules.matches(topic,"The Solar System explained"))
        assertFalse(MediaRules.matches(topic,"Sponsored solar system video"))
        assertFalse(MediaRules.matches(topic,"Solar systems"))
        assertTrue(MediaRules.videoEvidence("Solar system 12:30",""))
    }
    @Test fun protectsSensitiveControls(){
        assertTrue(MediaRules.unsafe("Subscribe now"))
        assertTrue(MediaRules.unsafe("Continue","com.netflix:id/payment_button"))
        assertTrue(MediaRules.unsafe("Sign in"))
        assertFalse(MediaRules.unsafe("Search"))
        assertTrue(MediaRules.suggestion("com.app:id/search_suggestion"))
        assertFalse(MediaRules.playButton("Play trailer"))
        assertTrue(MediaRules.pauseButton("Pause video"))
    }
    @Test fun paidControlsAreBlockedEvenWhenTheyLookLikePlayback() {
        for (label in listOf("Pay now", "Renew membership", "Rent", "Start trial", "Watch for £3.49", "Continue 4,99 €")) {
            assertTrue(label, MediaRules.unsafe(label))
        }
        assertTrue(MediaRules.unsafe("Play", "com.video:id/confirmPurchaseButton"))
        assertTrue(MediaRules.unsafe("Watch now", "com.video:id/startSubscription"))
        assertNull(MediaRules.parse("Play Example and subscribe on YouTube"))
        assertNull(MediaRules.parse("Search Netflix for Example and pay"))
        assertFalse(MediaRules.unsafe("Play season 3", "com.video:id/playButton"))
    }
    @Test fun linkedSearchRequiresTheSameQueryAsTheSelectedEditor(){
        assertTrue(MediaRules.sameSearchQuery("Breaking Bad", " breaking bad "))
        assertFalse(MediaRules.sameSearchQuery("Breaking Bad", "Breaking Bad trailer"))
        assertFalse(MediaRules.sameSearchQuery("Breaking Bad", null))
    }
    @Test fun submitSearchUsesExplicitSearchLabelsAndTheRequestedQuery(){
        assertTrue(MediaRules.submitSearchButton("Search", "solar system"))
        assertTrue(MediaRules.submitSearchButton("Submit search", "solar system"))
        assertTrue(MediaRules.submitSearchButton("Search for solar system", "solar system"))
        assertFalse(MediaRules.submitSearchButton("Open search", "solar system"))
        assertFalse(MediaRules.submitSearchButton("Search for solar weather", "solar system"))
    }
    @Test fun recognizesOnlyExactStremioSearchControlResourceNames(){
        assertTrue(MediaRules.stremioSearchButtonId("com.stremio.twod:id/searchButton"))
        assertTrue(MediaRules.stremioSearchButtonId("com.stremio.twod:id/action_search"))
        assertFalse(MediaRules.stremioSearchButtonId("com.stremio.twod:id/search_suggestion"))
        assertFalse(MediaRules.stremioSearchButtonId("com.stremio.twod:id/clear_search"))
        assertFalse(MediaRules.stremioSearchButtonId("search"))
    }
    @Test fun playbackUsesLiteralCommandsAndDistinctPlayerEvidence(){
        assertEquals(PlaybackControl.PAUSE,MediaRules.playbackCommand("Pause."))
        assertEquals(PlaybackControl.RESUME,MediaRules.playbackCommand("Resume playback."))
        assertNull(MediaRules.playbackCommand("Pause the download"))
        assertNull(MediaRules.playbackCommand("Pause and close the app"))
        assertNull(MediaRules.playbackButton("Watch now"))
        assertNull(MediaRules.playbackButton("Pause download"))
        assertFalse(MediaRules.playerEvidence("Pause","com.example:id/download_control"))
        assertTrue(MediaRules.playerEvidence("","com.example:id/videoPlayerControls"))
        assertEquals(PlaybackControl.PAUSE,MediaRules.uniquePlaybackControl(1,0))
        assertEquals(PlaybackControl.RESUME,MediaRules.uniquePlaybackControl(0,1))
        assertNull(MediaRules.uniquePlaybackControl(1,1))
        assertNull(MediaRules.uniquePlaybackControl(0,2))
        assertNull(MediaRules.uniquePlaybackControl(0,0))
    }
}
