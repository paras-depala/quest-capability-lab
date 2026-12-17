package dev.quest.assistant

import org.junit.Assert.*
import org.junit.Test

class PanelGeometryTest {
    private val id="11111111-0000-0000-0000-000000000001"
    private val pkg="com.stremio.twod"
    private fun panel(w:Int=1000,h:Int=600,x:Double=w/1000.0,y:Double=h/1000.0)="""
    VolumetricWindow {
      volumetricWindowToken: VolumetricWindowToken { scope = 1, token = horizonos.view.VolumetricWindowToken@abc, persistableToken = $id }
      windowContainerToken: WCT{RemoteToken{badcafe Task{aaa #123 type=standard}}}
      windowSize: Extent2i { width = $w, height = $h }
      bounds: Extent3f { width = $x, height = $y, depth = 0.0 }
      crop: Rect(0, 0 - $w, $h)
      creatorUid: 10070
      active: true
      visible: true
      wmTaskVisible: true
      effectivelyVisible: true
      drawn: true
      layerType: QUAD
      hosted: false
         taskId=23: $pkg/.Main bounds=[0,0][$w,$h] userId=0 visible=true
         topActivity=ComponentInfo{$pkg/.Main}
      topImmersive: false
    }
""".removePrefix("\n")
    private fun lookup(snapshot:String)=PanelGeometry.find(snapshot,pkg,10070)
    private val larger=panel(1500,900)
    private var writes=0
    private fun runResize(vararg frames:String, change:Int=50, allow:()->Boolean={true}, accept:Boolean=true):PanelResult{
        var frame=0
        return PanelGeometry.resize(pkg,10070,change,{frames.getOrNull(frame++)},{key,w,h->
            writes++
            assertEquals(id,key)
            assertEquals(if(change==50)1500 else 750,w)
            assertEquals(if(change==50)900 else 450,h)
            accept
        },allow,{})
    }

    @Test fun growthAndShrinkRequireTwoSpatialObservations(){
        assertTrue(runResize(panel(),panel(),panel(),larger,larger).verified)
        val smaller=panel(750,450)
        assertTrue(runResize(panel(),panel(),smaller,smaller,change=-25).verified)
        assertEquals(2,writes)
    }

    @Test fun wrongWindowTypeOwnerOrAmbiguityCannotDispatch(){
        val source=panel()
        assertNotNull(lookup(source))
        for(bad in listOf(source+source,source+source.replace(id,id.dropLast(1)+"2"),
            source.replace("hosted: false","hosted: true"),source.replace("QUAD","CYLINDER"),
            source.replace("topImmersive: false","topImmersive: true"),
            source.replace("visible: true","visible: false"),source.replace("10070","10071"),
            source.replace("userId=0","userId=10"),source.replace("standard","home"),
            source.replace("Rect(0, 0","Rect(0, 1"),source.replace(id,"123;echo"),
            source.replace("{$pkg/","{other.package/"),source.replace("drawn: true","drawn: false"))){
            assertNull(lookup(bad))
            assertFalse(runResize(bad,bad).verified)
        }
        assertEquals(0,writes)
    }

    @Test fun changedOrRevokedBeforeDispatch(){
        assertFalse(runResize(panel(),larger).verified)
        assertFalse(runResize(panel(),panel().replace("taskId=23","taskId=24")).verified)
        var checks=0
        assertFalse(runResize(panel(),panel(),allow={++checks<3}).verified)
        assertFalse(runResize(panel(),panel(),change=101).verified)
        assertFalse(runResize(panel(),panel(),change=-75).verified)
        assertEquals(0,writes)
    }

    @Test fun acceptedIsNotVerifiedAndNeverRetriesWrites(){
        val pixelsOnly=panel(1500,900,1.0,.6)
        assertFalse(runResize(panel(),panel(),pixelsOnly,pixelsOnly).verified)
        assertFalse(runResize(panel(),panel(),larger,panel()).verified)
        assertFalse(runResize(panel(),panel(),larger.replace("taskId=23","taskId=24"),larger,larger).verified)
        assertFalse(runResize(panel(),panel(),larger,larger,accept=false).verified)
        assertEquals(4,writes)
    }

    @Test fun spokenAndTypedRequestsUseLocalRoutingWhileWatching(){
        val expected=MediaConversation.Resize(PanelResizeRequest("stremio",50))
        for(phrase in listOf("Make Stremio 50% bigger","Make Stremio fifty percent bigger.")){
            val heard=QuietTranscript(phrase,.94f,.02f)
            assertEquals(expected,MediaConversation.parse(phrase))
            assertTrue(ContinuousVoice.accept(heard,true,false,""))
            assertEquals(VoiceTurn.Prompt(phrase),VoiceTurnRouter.route(heard,false,false,true))
            assertTrue(VoiceTurnRouter.route(heard.copy(confidence=.60f),false,false,true) is VoiceTurn.Ignored)
            assertFalse(ContinuousVoice.accept(heard,true,false,phrase))
        }
        assertFalse(MediaConversation.parse("Search YouTube for make Stremio 50% bigger") is MediaConversation.Resize)
        assertFalse(MediaConversation.parse("Make it 25% smaller and pause") is MediaConversation.Resize)
    }
}
