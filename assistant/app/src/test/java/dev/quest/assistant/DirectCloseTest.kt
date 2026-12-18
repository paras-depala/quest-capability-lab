package dev.quest.assistant

import java.util.concurrent.atomic.AtomicBoolean
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class DirectCloseTest {
    @Test fun parsesOnlySingleLiteralRequest(){
        for(text in listOf("Close Stremio.","Close Stremio 2D","Please close the Stremio app",
            "Force-stop Stremio two D","Close com.stremio.twod"))
            assertEquals(text,"com.stremio.twod",DirectClose.target(text))
        assertEquals("Stremio VR",DirectClose.target("Close Stremio VR"))
        assertEquals("YouTube",DirectClose.target("Close YouTube"))
        assertNull(DirectClose.target("Close all apps"))
        assertNull(DirectClose.target("Close Stremio and open YouTube"))
        assertNull(DirectClose.target("Do not close Stremio"))
        assertNull(DirectClose.target("Close it"))
    }
    private fun discovery(name:String,pkg:String,selectable:Boolean=true)=ActionResult("observed","Found app",JSONObject().put("matches",JSONArray().put(JSONObject().put("name",name).put("package",pkg).put("selectable",selectable))))
    @Test fun exactMatchUsesExistingDispatcherAndActualResult(){
        for(query in listOf("Stremio","Stremio 2D","com.stremio.twod")){
            val actions=mutableListOf<DeviceAction>()
            val answer=DirectClose.execute(query,AtomicBoolean(false),NativeExecutor{action,_->
                actions.add(action)
                if(action.name=="find_installed_apps")discovery("Stremio 2D","com.stremio.twod")
                else ActionResult("executed","Actual force-stop result")
            })
            assertEquals(listOf(DeviceAction("find_installed_apps","com.stremio.twod"),
                DeviceAction("force_stop_app","com.stremio.twod")),actions)
            assertTrue(answer.text.contains("Actual force-stop result"))
            assertTrue(answer.hasToolResults)
        }
    }
    @Test fun matchingLabelsAndPackagePrefixesCannotRedirectAStremioClose(){
        for(query in listOf("Stremio","Stremio 2D","com.stremio.twod")){
            for(pkg in listOf("com.stremio.one","com.stremio.vrone","com.stremio.twod.beta","com.example.fake")){
                val actions=mutableListOf<DeviceAction>()
                DirectClose.execute(query,AtomicBoolean(false),NativeExecutor{action,_->
                    actions.add(action)
                    discovery(query,pkg)
                })
                assertEquals(listOf(DeviceAction("find_installed_apps","com.stremio.twod")),actions)
            }
        }
    }
    @Test fun otherExplicitAppsRetainTheirDiscoveryAndCurrentTurnBinding(){
        val actions=mutableListOf<DeviceAction>()
        DirectClose.execute("Stremio VR",AtomicBoolean(false),NativeExecutor{action,_->
            actions.add(action)
            if(action.name=="find_installed_apps")discovery("Stremio VR","com.stremio.vrone")
            else ActionResult("executed","Closed")
        })
        assertEquals(listOf(DeviceAction("find_installed_apps","Stremio VR"),
            DeviceAction("force_stop_app","com.stremio.vrone")),actions)
    }
    @Test fun rejectsPartialAmbiguousProtectedAndCancelled(){
        for(result in listOf(discovery("Stremio Beta","com.stremio.beta"),discovery("Stremio","com.stremio.twod",false),discovery("Stremio","com.android.settings"))){
            val calls=mutableListOf<DeviceAction>()
            DirectClose.execute("Stremio",AtomicBoolean(false),NativeExecutor{a,_->calls.add(a);result})
            assertEquals(1,calls.size)
            assertEquals("find_installed_apps",calls.single().name)
        }
        var called=false
        DirectClose.execute("Stremio",AtomicBoolean(true),NativeExecutor{_,_->called=true;ActionResult("failed","Unexpected")})
        assertFalse(called)
    }
    @Test fun failedActionIsNotRetried(){
        var calls=0
        val answer=DirectClose.execute("Stremio",AtomicBoolean(false),NativeExecutor{a,_->calls++;if(a.name=="find_installed_apps")discovery("Stremio","com.stremio.twod") else ActionResult("unconfirmed","Check headset")})
        assertEquals(2,calls)
        assertTrue(answer.text.contains("Check headset"))
    }
}
