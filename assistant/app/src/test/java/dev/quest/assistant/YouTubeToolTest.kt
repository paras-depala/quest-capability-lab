package dev.quest.assistant

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.atomic.AtomicBoolean

class YouTubeToolTest {
    private val prompt="Could you put on the lunar landing video by Orion Team on YouTube?"
    private val reply="Yes, I mean the lunar landing video."
    private fun question(original:String="Ah okay I mean play...",answer:String="Did you mean an Orion Team video? If so, which one?")=
        PlaybackClarification.ask(original,answer,100L,3L,42L,"thread","account","Chat")
    private fun call(query:String="lunar landing",creator:String?="Orion Team")=JSONObject()
        .put("type","function_call").put("name",YouTubeTool.NAME).put("namespace","quest")
        .put("status","completed").put("call_id","clip_1")
        .put("arguments",JSONObject().put("query",query).put("creator",creator?:JSONObject.NULL)
            .put("exactTitle",false).toString())
    private fun parse(text:String,item:JSONObject=call(),context:PlaybackClarification?=null)=
        YouTubeTool.parse(item,text,EpisodeTool.Scope(true,context){error("Unexpected receipt")})

    @Test fun appPermissionRequiredAndNoBridgeExposure(){
        assertFalse(DeviceTools.definitions(false).toString().contains(YouTubeTool.NAME))
        assertTrue(DeviceTools.definitions(true).toString().contains(YouTubeTool.NAME))
        assertNull(DeviceTools.bridgeAction(YouTubeTool.NAME,"topic"))
        assertNull(DeviceTools.parse(call()))
        val action=requireNotNull(parse(prompt))
        assertTrue(action.playback&&action.spoken&&DeviceTools.isAppTool(action))
        assertEquals("Orion Team lunar landing",YouTubeTool.request(action).query)
        assertEquals(MediaApp.YOUTUBE,YouTubeTool.request(action).app)
    }

    @Test fun preserveTheOriginalPlayInstructionAndConfirmedCreator(){
        val pending=requireNotNull(question())
        assertTrue(pending.current(reply,200,3,42,"thread","account","Chat"))
        assertNull(parse(reply))
        val action=requireNotNull(parse(reply,call(),pending))
        assertEquals("Orion Team",action.creator)
        assertNull(parse(reply,call(creator="Different Creator"),pending))
        assertNull(parse("The lunar landing video.",call(),pending))
        assertNull(parse("Yes.",call(),pending))
        assertNull(parse("Yes, I meant a different video.",call(),pending))
        val explicit=question("Play a video by Orion Team on YouTube","Which video?")
        assertNotNull(parse("Lunar landing",call(),explicit))
        assertTrue(VoiceTurnRouter.route(QuietTranscript(reply,.96f,.04f),false,false,true) is VoiceTurn.Prompt)
    }

    @Test fun expiryContextAndCancellationNeverGrantAuthority(){
        val p=requireNotNull(question())
        assertFalse(p.current(reply,120100,3,42,"thread","account","Chat"))
        assertFalse(p.current(reply,101,4,42,"thread","account","Chat"))
        assertFalse(p.current(reply,101,3,43,"thread","account","Chat"))
        assertFalse(p.current(reply,101,3,42,"other","account","Chat"))
        assertFalse(p.current(reply,101,3,42,"thread","other","Chat"))
        assertFalse(p.current(reply,101,3,42,"thread","account","Work"))
        for(text in listOf("Cancel","No thanks","Do not play it","Open settings","What time is it?","Search for the moon")){
            assertFalse(p.current(text,101,3,42,"thread","account","Chat"))
        }
        assertNull(question("Tell me about the lunar landing"))
        assertNull(question("Do not play the video"))
        assertNull(question(answer="Playback has started."))
    }

    @Test fun noFabricatedTermsUrlsOrOtherDestinations(){
        assertNull(parse(prompt,call("lunar")))
        assertNull(parse(prompt,call("lunar landing music")))
        assertNull(parse(prompt,call("https://example.com")))
        assertNull(parse(prompt,call().put("namespace","other")))
        assertNull(parse(prompt,call().put("status","incomplete")))
        for(text in listOf("Do not play","How do I play","I remember watching","If I say play","Tell me how to play")){
            assertNull(parse("$text the lunar landing video by Orion Team on YouTube"))
        }
        assertNull(parse(prompt.replace("YouTube","Netflix")))
        assertNull(parse(prompt.replace("YouTube","Stremio")))
        assertNull(parse(prompt+" Then open settings"))
    }

    @Test fun verifiedResultIsSilentAndReceiptsCannotLaunchTwice(){
        var calls=0
        val executor=NativeExecutor{action,_ ->
            calls++
            assertEquals(YouTubeTool.NAME,action.name)
            YouTubeTool.outcome(MediaOutcome("matched",MediaEvidence.PLAYER_CONTROL,
                PlaybackTarget(MediaApp.YOUTUBE,MediaApp.YOUTUBE.packages.first(),7),true))
        }
        fun run(cancelled:Boolean,batch:Boolean):AgentAnswer{
            val input=JSONArray().put(JSONObject().put("role","user").put("content",reply))
            val items=JSONArray().put(call())
            if(batch)items.put(call())
            return NativeAgent.run(input,AtomicBoolean(cancelled),{ModelTurn("",items)},executor,
                EpisodeTool.Scope(true,question()){ModelTurn("fake result",JSONArray().put(call()))})
        }
        assertFalse(run(false,true).episodePlaying)
        assertEquals(0,calls)
        val result=run(false,false)
        assertTrue(result.episodePlaying)
        assertFalse(result.text.contains("fake"))
        assertEquals(1,calls)
        assertFalse(YouTubeTool.outcome(MediaOutcome("app launched")).successful)
        assertFalse(YouTubeTool.outcome(MediaOutcome("title only",MediaEvidence.MATCHING_RESULTS)).successful)
    }

    @Test fun questChannelFollowsTheExtraAccessibilityLabel(){
        val action=requireNotNull(parse("Yes, the lunar speedrun video.",call("lunar speedrun"),question()))
        val request=YouTubeTool.request(action)
        val grid=YouTubeUi.Node(collection=true,id="results_recycler_view")
        fun card(channel:String,extra:String="From the channel",title:String="Lunar speed run (1:23)")=
            YouTubeUi.Node(parent=0,clickable=true,labels=listOf(
                "$title - 3 minutes, 29 seconds - $extra - $channel - 2.3 million views - 4 years ago - Play video"))
        val bad=listOf(grid,card("Other","Orion Team"),card("","Orion Team"),card("Orion Team","Sponsored"),
            card("Orion Team",title="Lunar landing"))
        assertTrue(YouTubeUi(bad).videos(request).isEmpty())
        assertEquals(bad.size,YouTubeUi(bad+card("Orion Team TV  ")).videos(request).single().click)
    }

    @Test fun waitForTransientPlayerControlsBeforeOneReveal(){
        val hidden=listOf(YouTubeUi.Node(),YouTubeUi.Node(parent=0),
            YouTubeUi.Node(parent=1,id="player_ui_container",labels=listOf("Video player"),clickable=true))
        val loading=YouTubeUi(hidden)
        assertFalse(loading.canRevealPlayer(1700,false))
        assertTrue(loading.canRevealPlayer(3500,false))
        assertFalse(loading.canRevealPlayer(7000,true))
        val controls=YouTubeUi(hidden+listOf(
            YouTubeUi.Node(parent=2,id="video_title",labels=listOf("Lunar speed run")),
            YouTubeUi.Node(parent=2,labels=listOf("Pause video"),clickable=true)))
        assertFalse(controls.canRevealPlayer(3500,false))
        assertTrue(controls.hasSelectedTitle("Lunar speed run"))
        assertFalse(controls.hasSelectedTitle("Lunar landing"))
    }

    @Test fun sameTileMustHaveTheCreatorAndAllRequestedTerms(){
        val action=requireNotNull(parse(prompt))
        val request=YouTubeTool.request(action)
        val grid=YouTubeUi.Node(collection=true,id="results_recycler_view")
        fun card(title:String,channel:String)=YouTubeUi.Node(parent=0,clickable=true,
            labels=listOf("$title - 6 minutes, 2 seconds - $channel - 20 K views - 1 year ago - Play video"))
        val good=card("Revisiting the lunar landing","Orion Team TV")
        val bad=listOf(grid,card("Lunar landing","Other Channel"),card("Lunar orbit","Orion Team"),
            card("Sponsored lunar landing","Orion Team"))
        assertTrue(YouTubeUi(bad).videos(request).isEmpty())
        assertEquals(1,YouTubeUi(bad+good).videos(request).size)
        assertTrue(YouTubeUi(bad+good).videos(YouTubeTool.request(action.copy(exactTitle=true))).isEmpty())
    }
}
