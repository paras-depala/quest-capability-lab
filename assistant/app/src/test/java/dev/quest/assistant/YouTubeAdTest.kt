package dev.quest.assistant

import dev.quest.assistant.YouTubeUi.Node
import org.junit.Assert.*
import org.junit.Test

class YouTubeAdTest {
    private val player=listOf(
        Node(viewClass="android.widget.FrameLayout"),
        Node(parent=0,viewClass="android.view.ViewGroup"),
        Node(parent=0,id="player_ui_container",labels=listOf("Video player"),
            viewClass="android.view.ViewGroup",clickable=true)
    )
    private val skip=Node(parent=2,id="skip_ad_button_container",clickable=true)
    private val direct=Node(parent=2,labels=listOf("Skip ad"),clickable=true)
    private val counter=Node(parent=2,labels=listOf("Ad 1 of 2"))
    private val paired=player+skip+Node(parent=3,labels=listOf("Skip"))+Node(parent=3,labels=listOf("Skip ad"))
    private val title=Node(parent=2,id="video_title",labels=listOf("Current video"))
    private val sidebar=Node(parent=0,id="engagement_panel_top_level_container",collection=true,viewClass="android.widget.ScrollView")
    private val list=Node(parent=3,id="panel2_content_section_list",collection=true)

    @Test fun barePlayerAndCountdownCanBeWatchedButNeverClicked() {
        assertTrue(YouTubeUi(player).adPlayer())
        assertNull(YouTubeUi(player).skipControl(null))
        assertTrue(YouTubeUi(player+title+direct.copy(labels=listOf("Pause"))).adPlayer())
        assertFalse(YouTubeUi(player.dropLast(1)).adPlayer())
        for(label in listOf("Ad 1 of 2","Ad • 0:11","Skip in 5","Skip ads in 3 seconds","Ad ends in 4 seconds",
            "Skip ad in 5s","Skip in 0:03")){
            val screen=YouTubeUi(player+counter.copy(parent=0,labels=listOf(label)))
            assertTrue(label,screen.adVisible())
            assertTrue(label,screen.adPlayer())
            assertNull(screen.skipControl(null))
        }
    }

    @Test fun sixNodePrerollNeedsNoPriorHeadingInABoundWindow() {
        val ui=YouTubeUi(paired)
        assertTrue(ui.adPlayer())
        assertEquals(3,ui.skipControl(null))
        assertEquals(3,ui.skipControl("Current video"))
        assertNull(ui.skipAd("Current video"))
        assertEquals(3,ui.skipAd("Current video",true))
        val attached=YouTubeUi(paired+title)
        assertEquals(3,attached.skipControl("Current Video."))
        assertNull(attached.skipControl("Another video"))
        assertNull(attached.skipControl(""))
        val conflict=YouTubeUi(paired+title+title.copy(labels=listOf("Another video")))
        assertFalse(conflict.adPlayer())
        assertNull(conflict.skipControl("Current video"))
        assertNull(conflict.skipAd("Current video",true))
    }

    @Test fun exactPlayerControlsWorkWithoutClickingAHeadingOrCreatives() {
        for(label in listOf("Skip ad","Skip ads")){
            val action=direct.copy(labels=listOf(label))
            val ready=YouTubeUi(player+counter+action)
            assertEquals(4,ready.skipControl(null))
            assertEquals("skip_label=true skip_ready=false",ready.skipState("Selected",false))
            assertEquals("skip_label=true skip_ready=true",ready.skipState("Selected",true))
            assertEquals(4,YouTubeUi(player+counter+action.copy(parent=0)).skipControl(null))
            val holder=Node(parent=2,clickable=true)
            val nested=YouTubeUi(player+holder+Node(parent=3,labels=listOf(label)))
            assertTrue(nested.adPlayer())
            assertEquals(3,nested.skipControl(null))
            assertNull(YouTubeUi(listOf(counter.copy(parent=null),action.copy(parent=null))).skipControl(null))
        }
        for(label in listOf("Skip","Skip ahead","Skip in 4","Skip intro","Buy","Visit advertiser","Play","Next"))
            assertNull(label,YouTubeUi(player+counter+direct.copy(labels=listOf(label))).skipControl(null))
        for(id in listOf("video_title","video_card","ad_creative","ad_cta","ad_link","sign_in","buy_now")){
            assertNull(id,YouTubeUi(player+counter+direct.copy(id=id)).skipControl(null))
            assertNull(id,YouTubeUi(player+Node(parent=2,id=id)+direct.copy(parent=3)).skipControl(null))
        }
        assertNull(YouTubeUi(player+counter+direct.copy(labels=listOf("Skip ad","Buy now"))).skipControl(null))
        assertNull(YouTubeUi(paired+direct).skipControl(null))
        assertNull(YouTubeUi(player+Node(parent=2,clickable=true)+
            Node(parent=3,id="ad_cta",labels=listOf("Skip ad"))).skipControl(null))
    }

    @Test fun noDisabledIncompleteOrAmbiguousContainer() {
        val waiting=YouTubeUi(paired.toMutableList().apply{this[3]=skip.copy(enabled=false)})
        assertTrue(waiting.adPlayer())
        assertNull(waiting.skipControl(null))
        assertNull(YouTubeUi(player+counter+direct.copy(enabled=false)).skipControl(null))
        assertNull(YouTubeUi(paired.dropLast(1)).skipControl(null))
        assertNull(YouTubeUi(player+skip+Node(parent=3,labels=listOf("Skip ad"))).skipControl(null))
        assertNull(YouTubeUi(paired.dropLast(1)+Node(parent=3,labels=listOf("Skip in 2"))).skipControl(null))
        assertNull(YouTubeUi(paired+Node(parent=3,labels=listOf("Details"))).skipControl(null))
        assertNull(YouTubeUi(paired+Node(parent=5,labels=listOf("Buy now"))).skipControl(null))
        assertNull(YouTubeUi(paired.toMutableList().apply{this[4]=this[4].copy(clickable=true)}).skipControl(null))
    }

    @Test fun anEngagementSidebarCannotSupplyTheAdOrHijackASkip() {
        val panel=player+sidebar+title.copy(parent=3)+list+title.copy(parent=5,labels=listOf("Recommendation"))
        assertTrue(YouTubeUi(panel).adPlayer())
        assertNull(YouTubeUi(panel+direct.copy(parent=5)).skipControl(null))
        assertNull(YouTubeUi(panel+counter.copy(parent=5)+direct.copy(parent=3)).skipControl("Current video"))
        val ready=YouTubeUi(panel+counter+direct)
        assertEquals(8,ready.skipControl("Current video"))
        assertEquals(8,ready.skipControl(null))
        assertNull(ready.skipControl("Recommendation"))
        assertNull(YouTubeUi(panel+title.copy(labels=listOf("Other"))+direct).skipControl("Current video"))
    }

    @Test fun neverAttachToAnUnrelatedListFormOrPrompt() {
        for(block in listOf(Node(parent=0,collection=true),Node(parent=0,scrollable=true),
            Node(parent=0,id="results_recycler_view"),Node(parent=0,id="panel2_content_section_list"),
            Node(parent=0,id="payment_dialog"),Node(parent=0,labels=listOf("Do more with YouTube")),
            Node(parent=0,password=true),Node(parent=0,editable=true),player[2])){
            val ui=YouTubeUi(paired+block)
            assertFalse(block.toString(),ui.adPlayer())
            assertNull(ui.skipControl(null))
            assertNull(ui.skipControl("Current video"))
        }
        assertFalse(YouTubeUi(listOf(title.copy(parent=null),counter.copy(parent=null))).adPlayer())
    }

    @Test fun consecutiveAdMarkerMustBelongToPlayer(){
        assertEquals(YouTubeAdGate.Part(1,2),YouTubeUi(player+counter).adPart())
        assertNull(YouTubeUi(player+sidebar+list+counter.copy(parent=4)).adPart())
        assertNull(YouTubeUi(player+counter+counter.copy(labels=listOf("Ad 2 of 2"))).adPart())
        for(label in listOf("Ad 3 of 2","Ad 1 of 2 text","Skip ad","Skip in 5"))
            assertNull(YouTubeUi(player+counter.copy(labels=listOf(label))).adPart())
    }
}
