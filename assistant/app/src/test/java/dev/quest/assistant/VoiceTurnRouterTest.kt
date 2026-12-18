package dev.quest.assistant

import org.junit.Assert.*
import org.junit.Test
class VoiceTurnRouterTest {
    private fun heard(text:String,score:Float=.90f,noSpeech:Float=.10f)=QuietTranscript(text,score,noSpeech)
    @Test fun exactEpisodeWithoutAppNameStaysLocalEvenWithChatEnabled(){
        val expected=MediaRequest(MediaApp.STREMIO,"Overlord",true,false,EpisodeSelection.Exact(EpisodeNumber(1,1)),stremio2DOnly=true)
        for(phrase in listOf("Play Overlord season one episode one.", "Play Overlord, season 1, episode 1, on Stremio 2D.",
            "Play Overlord. Season 1. Episode 1.", "Play Overlord S01E01")){
            assertEquals(VoiceTurn.Media(phrase,expected),VoiceTurnRouter.route(heard(phrase),false,false,true))
        }
        assertNull(MediaRules.parse("Play buy subscription season 1 episode 1"))
        assertNull(MediaRules.parse("Play Overlord season 1 episode 1 on another app"))
        assertNull(MediaRules.parse("Play Overlord on Netflix season 1 episode 1"))
        assertEquals(MediaApp.NETFLIX,MediaRules.parse("Play Overlord season 1 episode 1 on Netflix")?.app)
        assertNull(MediaRules.parse("Play Overlord"))
    }
    @Test fun acceptanceOpensLocallyWithoutAnAccount(){
        val phrase="Open Acceptance Checks"
        assertEquals(VoiceTurn.Control(UiSpeech("click",HeadsetAcceptance.TITLE)),
            VoiceTurnRouter.route(heard(phrase),false,false,false))
        assertTrue(VoiceTurnRouter.route(heard(phrase,.65f),false,false,true) is VoiceTurn.Control)
        assertTrue(VoiceTurnRouter.route(heard(phrase),false,false,true,true) is VoiceTurn.Ignored)
    }
    @Test fun conversationalSpeechDoesNotNeedWakeWord(){
        assertEquals(VoiceTurn.Prompt("What is two plus two?"),VoiceTurnRouter.route(heard("What is two plus two?",.65f),false,false,true))
        assertTrue(VoiceTurnRouter.route(heard("What is two plus two?",.3f),false,false,true) is VoiceTurn.Ignored)
        assertTrue(VoiceTurnRouter.route(heard("Hello",.9f,.9f),false,false,true) is VoiceTurn.Ignored)
    }
    @Test fun onlyClearLocalCommandsCanDispatch(){
        assertEquals(VoiceTurn.Control(UiSpeech("click","Permissions")),VoiceTurnRouter.route(heard("Open permissions"),false,false,true))
        assertEquals(VoiceTurn.Control(UiSpeech("check","Installed apps")),VoiceTurnRouter.route(heard("Assistant check Installed apps"),true,false,true))
        assertTrue(VoiceTurnRouter.route(heard("Open permissions",.65f),false,false,true) is VoiceTurn.Control)
        assertTrue(VoiceTurnRouter.route(heard("Approve"),false,false,true) is VoiceTurn.Ignored)
        assertEquals(VoiceTurn.Control(UiSpeech("open media","YOUTUBE")),
            VoiceTurnRouter.route(heard("Open YouTube"),false,false,false))
        assertEquals(VoiceTurn.Control(UiSpeech("click","Work avatar")),
            VoiceTurnRouter.route(heard("Switch to Work"),false,false,false))
    }
    @Test fun scopedMediaCommandsUseTheLocalRouteWithoutAnAccount(){
        val words="Search YouTube for solar system"
        assertEquals(VoiceTurn.Media(words,MediaRequest(MediaApp.YOUTUBE,"solar system",false,false)),
            VoiceTurnRouter.route(heard(words),false,false,false))
        assertEquals(VoiceTurn.Media(words,MediaRequest(MediaApp.YOUTUBE,"solar system",false,false)),
            VoiceTurnRouter.route(heard(words,.70f),false,false,true))
        assertTrue(VoiceTurnRouter.route(heard(words),true,false,true) is VoiceTurn.Ignored)
        assertTrue(VoiceTurnRouter.route(heard(words),false,true,true) is VoiceTurn.Ignored)
        assertTrue(VoiceTurnRouter.route(heard("Open YouTube"),false,false,true,true) is VoiceTurn.Ignored)
    }
    @Test fun recognisableStremioEpisodeOffersReviewBeforeAnyUncertainVoiceAction() {
        val phrase="Play Breaking Bad season 1 episode 1 in Stremio 2D"
        val request=MediaRules.parse(phrase)!!
        assertEquals(VoiceTurn.Media(phrase,request,reviewFirst=true),
            VoiceTurnRouter.route(heard(phrase,.67f),false,false,false))
        assertEquals(VoiceTurn.Media(phrase,request),
            VoiceTurnRouter.route(heard(phrase),false,false,false))
        assertTrue(VoiceTurnRouter.route(heard(phrase,.40f),false,false,false) is VoiceTurn.Ignored)
        assertTrue(VoiceTurnRouter.route(heard(phrase),true,false,false) is VoiceTurn.Ignored)
        assertTrue(VoiceTurnRouter.route(heard(phrase),false,true,false) is VoiceTurn.Ignored)
    }

    @Test fun transcribedStremioNameKeepsTheEpisodeOnTheLocalRouteWithChatEnabled(){
        val phrase = "Play example season 1 episode 6 in Stromio 2D."
        val request = MediaRequest(MediaApp.STREMIO, "example", true, false,
            EpisodeSelection.Exact(EpisodeNumber(1, 6)), stremio2DOnly = true)
        assertEquals(VoiceTurn.Media(phrase, request),
            VoiceTurnRouter.route(heard(phrase), false, false, true))
        assertEquals(VoiceTurn.Media(phrase, request, reviewFirst = true),
            VoiceTurnRouter.route(heard(phrase, .67f), false, false, true))
        assertTrue(VoiceTurnRouter.route(heard(phrase), true, false, true) is VoiceTurn.Ignored)
    }

    @Test fun compressedPhoneticAppNameStillRoutesToAnEpisodeForReview(){
        val words = "Play Example Season 3 Episode 2 in StramuO2D."
        val request = MediaRequest(MediaApp.STREMIO, "Example", true, false,
            EpisodeSelection.Exact(EpisodeNumber(3, 2)), stremio2DOnly = true, confirmAppName = true)
        assertEquals(VoiceTurn.Media(words, request), VoiceTurnRouter.route(heard(words), false, false, true))
        assertEquals(VoiceTurn.Media(words, request, reviewFirst = true),
            VoiceTurnRouter.route(heard(words, .67f), false, false, true))
        assertEquals(request.copy(confirmAppName = false), MediaRules.parse(words.replace("StramuO2D", "Stremio2D")))
        assertNull(MediaRules.parse("Play Example in StramuO2D"))
        assertNull(MediaRules.parse("Play Example S03E02 in StramuO"))
        assertNull(MediaRules.parse("Play Example S03E02 in Other2D"))
        assertNull(MediaRules.parse("Play the next episode in StramuO2D"))
        assertNull(MediaRules.parse("Don't play Example S03E02 in StramuO2D"))
        assertNull(MediaRules.parse("Play buy subscription S03E02 in StramuO2D"))
    }

    @Test fun blockedContextsDoNotSubmit(){
        assertTrue(VoiceTurnRouter.route(heard("Tell me a story"),true,false,true) is VoiceTurn.Ignored)
        assertTrue(VoiceTurnRouter.route(heard("Tell me a story"),false,true,true) is VoiceTurn.Ignored)
        assertTrue(VoiceTurnRouter.route(heard("Tell me a story"),false,false,false) is VoiceTurn.Ignored)
        assertEquals(VoiceTurn.Control(UiSpeech("stop")),VoiceTurnRouter.route(heard("Stop"),false,true,true))
    }
    @Test fun approvalEndpointIsShorterButStillRequiresSpeech(){
        val e=QuietEndpoint(35,7)
        repeat(12){e.accept(true)}
        repeat(34){assertEquals(QuietEndpoint.Event.CONTINUE,e.accept(false))}
        assertEquals(QuietEndpoint.Event.COMPLETE,e.accept(false))
        assertFalse(heard("Approve",.65f).usableForControl())
    }
}
