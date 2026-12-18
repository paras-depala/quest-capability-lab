package dev.quest.assistant

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.atomic.AtomicBoolean

class NativeAgentTest {
    private fun call(name:String="select_avatar",args:String="{\"avatar\":\"Work\"}",id:String="call_a",namespace:String="quest")=
        JSONObject().put("type","function_call").put("name",name).put("namespace",namespace)
            .put("call_id",id).put("arguments",args).put("status","completed")
    private fun turn(vararg rows:JSONObject)=ModelTurn("",JSONArray(rows.toList()))
    private fun start()=JSONArray().put(JSONObject().put("role","user").put("content","Do it"))
    private fun ok()=ActionResult("executed","Verified")
    @Test fun contextualChoiceIsSingleAndBoundToPrompt(){
        val input=start()
        input.getJSONObject(0).put("content","freeze the video")
        val pause=call("current_media","""{"action":"pause"}""")
        fun runChoice(vararg calls:JSONObject)=NativeAgent.run(input,AtomicBoolean(false),{turn(*calls)},
            NativeExecutor{_,_->error("No direct action")},mediaChoice="pause").mediaChoice
        assertEquals("pause",runChoice(pause))
        assertNull(runChoice(pause,pause))
        assertNull(runChoice(call("current_media","""{"action":"resume"}""")))
        input.getJSONObject(0).put("content","do not freeze the video")
        assertNull(runChoice(pause))
        assertEquals(1,DeviceTools.definitions(true,false,true,true,"pause").getJSONObject(0).getJSONArray("tools").length())
    }
    @Test fun namespaceDefinitionsAndArguments(){
        val ns=DeviceTools.definitions().getJSONObject(0)
        assertEquals("namespace",ns.getString("type"))
        assertEquals("quest",ns.getString("name"))
        assertEquals(5,ns.getJSONArray("tools").length())
        assertEquals(11,DeviceTools.definitions(true).getJSONObject(0).getJSONArray("tools").length())
        assertEquals(DeviceAction("find_installed_apps","YouTube"),DeviceTools.parse(call("find_installed_apps","{\"query\":\"YouTube\"}")))
        assertEquals(DeviceAction("launch_installed_app","com.example.video"),DeviceTools.parse(call("launch_installed_app","{\"package\":\"com.example.video\"}")))
        assertNull(DeviceTools.parse(call("launch_installed_app","{\"package\":\"https://example.com\"}")))
        assertNull(DeviceTools.bridgeAction("launch_installed_app","com.example.video"))
        assertEquals(DeviceAction("select_avatar","Work"),DeviceTools.parse(call()))
        assertNull(DeviceTools.parse(call(args="{\"avatar\":\"Work\",\"extra\":1}")))
        assertNull(DeviceTools.parse(call(args="{\"avatar\":1}")))
        assertNull(DeviceTools.parse(call(args="{\"avatar\":\"Work\"} trailing")))
        assertNull(DeviceTools.parse(call(namespace="other")))
        assertNull(DeviceTools.parse(call("open_website","{\"site\":\"https://unknown.invalid\"}")))
        assertNull(DeviceTools.parse(call("close_app","{\"app\":\"Stremio\"}")))
        assertNull(DeviceTools.parse(call("show_message","{\"message\":\""+("x".repeat(161))+"\"}")))
        assertNull(DeviceTools.parse(call().put("status","incomplete")))
        assertNull(DeviceTools.parse(call().put("async",true)))
        assertNull(DeviceTools.bridgeAction("get_status",""))
        assertNotNull(DeviceTools.bridgeAction("open_website","youtube"))
    }
    @Test fun literalStremioRequestsRejectModelSubstitutionsBeforeDispatch(){
        for(prompt in listOf("Open Stremio","Close Stremio 2D")){
            val input=start()
            input.getJSONObject(0).put("content",prompt)
            for(proposal in listOf(call("find_installed_apps","""{"query":"Stremio VR"}"""),
                call("launch_installed_app","""{"package":"com.stremio.one"}"""),
                call("force_stop_app","""{"package":"com.stremio.vrone"}"""),
                call(if(prompt.startsWith("Open"))"force_stop_app" else "launch_installed_app",
                    """{"package":"com.stremio.twod"}"""),
                call("open_website","""{"site":"youtube"}"""))){
                val answer=NativeAgent.run(input,AtomicBoolean(false),{turn(proposal)},
                    NativeExecutor{_,_->error("Unexpected substitute")})
                assertFalse(answer.hasToolResults)
                assertTrue(answer.text.contains("Stremio 2D"))
            }
        }
    }
    @Test fun verified2DTargetStillRequiresNormalDiscoveryAndExecution(){
        val input=start()
        input.getJSONObject(0).put("content","Open Stremio")
        val actions=mutableListOf<DeviceAction>()
        NativeAgent.run(input,AtomicBoolean(false),{
            when(actions.size){
                0->turn(call("find_installed_apps","""{"query":"Stremio"}"""))
                1->turn(call("launch_installed_app","""{"package":"com.stremio.twod"}""",id="call_b"))
                else->ModelTurn("Done",JSONArray())
            }
        },NativeExecutor{action,_->actions.add(action);ok()})
        assertEquals(listOf(DeviceAction("find_installed_apps","Stremio"),
            DeviceAction("launch_installed_app","com.stremio.twod")),actions)
    }
    @Test fun resultAndReasoningAreReplayed(){
        val reasoning=JSONObject().put("type","reasoning").put("encrypted_content","opaque")
        val first=turn(reasoning,call())
        var requests=0;var executions=0
        val answer=NativeAgent.run(start(),AtomicBoolean(false),{input->
            requests++
            if(requests==1)first else{
                assertEquals(4,input.length())
                assertEquals(reasoning.toString(),input.getJSONObject(1).toString())
                assertEquals("function_call",input.getJSONObject(2).getString("type"))
                val result=input.getJSONObject(3)
                assertEquals("function_call_output",result.getString("type"))
                assertEquals("call_a",result.getString("call_id"))
                assertEquals("executed",JSONObject(result.getString("output")).getString("status"))
                ModelTurn("Done",JSONArray())
            }
        },NativeExecutor{a,_ -> executions++;assertEquals(DeviceAction("select_avatar","Work"),a);ok()})
        assertEquals(2,requests);assertEquals(1,executions)
        assertTrue(answer.hasToolResults);assertTrue(answer.text.contains("Device execution record"))
    }
    @Test fun denialStopsWithoutRetry(){
        var requests=0
        val answer=NativeAgent.run(start(),AtomicBoolean(false),{requests++;turn(call())},NativeExecutor{_,_->ActionResult("denied","User denied")})
        assertEquals(1,requests);assertTrue(answer.text.contains("denied"))
    }
    @Test fun repeatedCallIdCannotExecuteTwice(){
        var effects=0
        val answer=NativeAgent.run(start(),AtomicBoolean(false),{turn(call())},NativeExecutor{_,_->effects++;ok()})
        assertEquals(1,effects);assertTrue(answer.text.contains("repeated"))
    }
    @Test fun malformedAndParallelCallsDoNotExecute(){
        for(response in listOf(turn(call(args="[]")),turn(call(),call(id="call_b")),turn(call(namespace="other")),turn(call().put("status","incomplete")))){
            val result=NativeAgent.run(start(),AtomicBoolean(false),{response},NativeExecutor{_,_->throw AssertionError("Unexpected action")})
            assertFalse(result.hasToolResults);assertTrue(result.text.contains("Stopped"))
        }
    }
    @Test fun finiteLimitAndContinuationFailureRetainRecord(){
        var requests=0;var effects=0
        val cap=NativeAgent.run(start(),AtomicBoolean(false),{requests++;turn(call(id="call_"+requests))},NativeExecutor{_,_->effects++;ok()})
        assertEquals(NativeAgent.MAX_ACTIONS,effects);assertEquals(effects+1,requests);assertTrue(cap.text.contains("per-request limit"))
        var round=0
        val failed=NativeAgent.run(start(),AtomicBoolean(false),{if(round++==0)turn(call())else throw IllegalStateException("Network error")},NativeExecutor{_,_->ok()})
        assertTrue(failed.hasToolResults);assertTrue(failed.text.contains("Do not automatically retry"));assertTrue(failed.text.contains("executed"))
    }
    @Test fun cancellationAfterEffectRetainsActualRecord(){
        val cancelled=AtomicBoolean(false);var requests=0
        val r=NativeAgent.run(start(),cancelled,{requests++;turn(call())},NativeExecutor{_,flag->flag.set(true);ok()})
        assertEquals(1,requests);assertTrue(r.hasToolResults);assertTrue(r.text.contains("not been undone"))
    }
}
