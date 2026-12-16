package dev.quest.assistant

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.atomic.AtomicBoolean

class EpisodeToolTest {
    private val first=EpisodeNumber(1,1)
    private val original="Play Overlord Season 1 Episode 1 on Strem U2D."
    private fun call(title:String="Overlord",season:Any=1,episode:Any=1)=JSONObject()
        .put("type","function_call").put("name",EpisodeTool.NAME).put("namespace","quest")
        .put("status","completed").put("call_id","test_1")
        .put("arguments",JSONObject().put("title",title).put("season",season).put("episode",episode).toString())
    private fun turn(vararg calls:JSONObject)=ModelTurn("",JSONArray(calls.toList()))

    @Test fun wordingsAndVoiceRouting(){
        val phrases=listOf(original,"Could you play episode one of season one of Overlord on Stremio 2D?",
            "Please put on Overlord S01E01 in Stream IO", "I want to watch Overlord season one episode one",
            "Start Overlord, season 1, episode 1 in Stremio", "Play Overlord season 1 episode 1")
        for(text in phrases){
            assertTrue(text,EpisodeTool.matches(text,"Overlord",first))
            assertEquals(DeviceAction(EpisodeTool.NAME,"Overlord",first,true),EpisodeTool.parse(call(),text,true))
        }
        assertTrue(EpisodeTool.matches("Can you put on Breaking Bad season two episode one please",
            "Breaking Bad",EpisodeNumber(2,1)))
        assertTrue(VoiceTurnRouter.route(QuietTranscript(original,.9f,.1f),false,false,true) is VoiceTurn.Prompt)
        assertTrue(VoiceTurnRouter.route(QuietTranscript(phrases.last(),.9f,.1f),false,false,true) is VoiceTurn.Media)
        assertNull(DeviceTools.parse(call()))
        assertNull(DeviceTools.bridgeAction(EpisodeTool.NAME,"Overlord"))
    }

    @Test fun plainEpisodeFirstAndOrdinalsReachTheSameTool(){
        val prompts=listOf(
            "Play episode one of season one of Overlord on Stremio 2D",
            "Play season 1 episode 1 of Overlord in Stremio",
            "Play the first episode of the first season of Overlord on Stremio",
            "Please start the 1st episode of Overlord season 1",
            "Play Overlord season number one episode number one on Stremio"
        )
        for(p in prompts){
            assertNull(p,MediaRules.parse(p))
            assertTrue(p,VoiceTurnRouter.route(QuietTranscript(p,.9f,.1f),false,false,true) is VoiceTurn.Prompt)
            assertTrue(p,EpisodeTool.matches(p,"Overlord",first))
            assertFalse(p,EpisodeTool.matches(p,"Overlord",EpisodeNumber(1,2)))
        }
        assertTrue(EpisodeTool.matches("Watch the second episode of the third season of Overlord","Overlord",EpisodeNumber(3,2)))
        assertFalse(EpisodeTool.matches("Play the second episode of Overlord","Overlord",first))
        assertEquals(EpisodeSelection.Incomplete, MediaRules.parse("Play the second episode of Overlord on Stremio")?.episode)
        assertEquals(EpisodeSelection.Incomplete, MediaRules.parse("Play Overlord season one on Stremio")?.episode)
        assertFalse(EpisodeTool.matches("Play the first episode of season one of Overlord on another device","Overlord",first))
    }

    @Test fun plainTitleFirstConversationRunsLocallyWithoutGuessing(){
        for(p in listOf("I want to watch Overlord season one episode one",
            "Could you play Overlord season one episode one on Stremio 2D",
            "Please put on Overlord S01E01","Can you put on Overlord season 1 episode 1 please")){
            val turn=VoiceTurnRouter.route(QuietTranscript(p,.92f,.01f),false,false,true)
            assertTrue(p,turn is VoiceTurn.Media)
            val request=(turn as VoiceTurn.Media).request
            assertEquals("overlord",MediaRules.normalized(request.query))
            assertEquals(EpisodeSelection.Exact(first),request.episode)
            assertTrue(request.stremio2DOnly)
        }
        for(p in listOf(original,"I want to watch Overlord season 1 on Netflix",
            "Could you play Overlord S01E01 and then stop","I want to watch Overlord episode one",
            "I want to watch Overlord S01E01 on another device","I want to watch Overlord S01E01 or S01E02")){
            assertNull(p,EpisodeTool.local(p))
        }
    }

    private fun runAgent(text:String,spoken:Boolean,cancelled:AtomicBoolean,executor:NativeExecutor,
                         request:(JSONArray,Boolean)->ModelTurn):AgentAnswer {
        val input=JSONArray().put(JSONObject().put("role","user").put("content",text))
        return NativeAgent.run(input,cancelled,{ request(it,true) },executor,
            EpisodeTool.Scope(spoken){ request(it,false) })
    }

    @Test fun modelHasPlaybackOnTheFirstTurnRegardlessOfWording(){
        val p="I wanna watch Overlord Season 1 Episode 1."
        assertTrue(VoiceTurnRouter.route(QuietTranscript(p,.91f,.04f),false,false,true) is VoiceTurn.Prompt)
        assertFalse(EpisodeTool.candidate(p))
        var dispatched=0
        val exec=NativeExecutor{a,_->
            assertTrue(a.spoken)
            assertEquals("Overlord",a.value)
            assertEquals(first,a.episode)
            dispatched++
            ActionResult("observed","Verified")
        }
        val answer=runAgent(p,true,AtomicBoolean(),exec){_,offer->
            if(offer)turn(call()) else ModelTurn("Confirmed",JSONArray())
        }
        assertEquals(1,dispatched)
        assertEquals(true,answer.episodeReceipt)
        val old=JSONArray().put(JSONObject().put("role","user").put("content",p))
        NativeAgent.run(old,AtomicBoolean(),{turn(call())},exec)
        old.put(JSONObject().put("role","user").put("content","What is my battery level?"))
        NativeAgent.run(old,AtomicBoolean(),{turn(call())},exec,EpisodeTool.Scope(true){error("no receipt")})
        assertEquals(1,dispatched)
        val names=DeviceTools.definitions(true).getJSONObject(0).getJSONArray("tools")
        assertEquals(1,(0 until names.length()).count{names.getJSONObject(it).getString("name")==EpisodeTool.NAME})
        assertFalse(DeviceTools.definitions(false).toString().contains(EpisodeTool.NAME))
    }

    @Test fun modelProposalsStillRequireAnExplicitEpisode(){
        val reordered="I wanna watch episode one of season one of Overlord on Stremio"
        assertNull(MediaRules.parse(reordered))
        assertNotNull(EpisodeTool.parse(call(),reordered,true))
        for(blocked in listOf("I don't wanna watch Overlord season 1 episode 1",
            "I wanna know how to watch Overlord season 1 episode 1",
            "I wanna watch Overlord season one episode one on Netflix",
            "I wanna watch Overlord season 1 episode 1 or season 2 episode 2",
            "I wanna watch Overlord season one episode one and then stop")){
            assertNull(blocked,MediaRules.parse(blocked))
            assertNull(blocked,EpisodeTool.parse(call(),blocked,true))
        }
    }

    @Test fun unfamiliarPhrasingCanReachModelButCannotInventAnEpisode(){
        for(text in listOf("Would you mind getting Overlord season one episode one going for me?",
            "Could you play Overlord season one episode one for me right now",
            "Pop on the first episode of season one of Overlord please",
            "Overlord S01E01 would be great right now, could you get that playing?",
            "I'd love to see Overlord season one episode one on Stremio")){
            assertNull(text,MediaRules.parse(text))
            assertNotNull(text,EpisodeTool.parse(call(),text,true))
            assertNull(text,EpisodeTool.parse(call("Breaking Bad"),text,true))
            assertNull(text,EpisodeTool.parse(call(episode=2),text,true))
        }
        for(text in listOf("Who directed Overlord S01E01?", "How can I watch Overlord S01E01",
            "I saw Overlord S01E01 yesterday", "Don't put on Overlord S01E01",
            "Pop on Overlord S01E01 on another device","Could you get Overlord S01E01 playing in VLC",
            "I'd love Overlord S01E01 and open settings","I wonder if Overlord S01E01 is any good",
            "Play Overlord S01E01 followed by S01E02", "Imagine playing Overlord S01E01")){
            assertNull(text,EpisodeTool.parse(call(),text,true))
        }
    }

    @Test fun noInventedTargetOrArguments(){
        for(text in listOf("Never play Overlord S01E01", "Play Overlord S01E01 on Netflix",
            "Start Overlord S01E01 and then play another","Play Overlord S01E01 or S01E02",
            "Play Overlord episode one","Play Overlord season one episode one in another player",
            "Play Overlord season 1 episode 1 trailer", "Play Overlord season 1 episode 1 and stop",
            "Show me how to play Overlord S01E01","Play Overlord S01E01 on Stream IO and buy a pass")){
            assertFalse(text,EpisodeTool.matches(text,"Overlord",first))
        }
        for(bad in listOf(call("Breaking Bad"),call("Lord"),call(episode=2),call(season="1"),call(episode=1.1),
            call().put("namespace","other"),call().put("name","launch_installed_app"),call().put("async",true),
            call().put("status","in_progress"),call().put("arguments","{}"))){
            assertNull(EpisodeTool.parse(bad,original,false))
        }
    }

    @Test fun onlyVerifiedMatchingEpisodeReturnsSuccess(){
        val check=StremioPlaybackCheck("com.stremio.twod","test",EpisodeSelection.Exact(first))
        check.episode=first
        check.directDispatched=true
        val result=MediaOutcome("Playing",MediaEvidence.PLAYER_CONTROL,
            episode=StremioEpisodeCursor("tt1234567","Overlord",first))
        assertFalse(EpisodeTool.outcome(check,first,result).successful)
        check.episodeConfirmed=true
        check.playbackObserved=true
        check.stopAt="playback-observed"
        assertTrue(EpisodeTool.outcome(check,first,result).successful)
        assertFalse(EpisodeTool.outcome(check,first,result.copy(episode=null)).successful)
        assertFalse(EpisodeTool.outcome(check,first,result.copy(evidence=MediaEvidence.STOPPED)).successful)
        assertFalse(EpisodeTool.outcome(check,EpisodeNumber(1,2),result).successful)
    }

    @Test fun resultReturnedWithoutSecondEffectOrFalseSuccess(){
        for(status in listOf("observed","unverified")){
            var requests=0
            var launches=0
            val result=runAgent(original,false,AtomicBoolean(false),NativeExecutor{action,_->
                assertEquals(first,action.episode)
                launches++
                ActionResult(status,"Local verdict")
            }){items,offer->
                requests++
                if(offer)turn(call()) else {
                    assertEquals(3,items.length())
                    assertEquals("function_call_output",items.getJSONObject(2).getString("type"))
                    assertEquals("test_1",items.getJSONObject(2).getString("call_id"))
                    assertEquals(status,JSONObject(items.getJSONObject(2).getString("output")).getString("status"))
                    ModelTurn("Invented success",JSONArray().put(call()))
                }
            }
            assertEquals(2,requests)
            assertEquals(1,launches)
            assertEquals("Local verdict",result.text)
            assertEquals(true,result.episodeReceipt)
            assertEquals(status=="observed",result.episodePlaying)
        }
    }

    @Test fun cancellationDenialBatchAndLostContinuation(){
        val cancel=AtomicBoolean(false)
        val never=NativeExecutor{_,_->error("Unexpected action")}
        runAgent(original,false,cancel,never){_,_->turn(call(),call())}
        assertTrue(runCatching{runAgent(original,false,cancel,never){_,_->cancel.set(true);turn(call())}}.isFailure)
        val denied=runAgent(original,false,AtomicBoolean(),NativeExecutor{_,_->ActionResult("denied","Denied")}){_,offer->
            assertTrue(offer);turn(call())
        }
        assertEquals("Denied",denied.text)
        assertFalse(denied.episodePlaying)
        var actions=0
        val lost=runAgent(original,false,AtomicBoolean(),NativeExecutor{_,_->
            actions++;ActionResult("observed","Verified")
        }){_,offer->if(offer)turn(call()) else error("disconnected")}
        assertEquals(1,actions)
        assertEquals(false,lost.episodeReceipt)
        assertTrue(lost.episodePlaying)
        assertEquals("Verified",lost.text)
    }
}
