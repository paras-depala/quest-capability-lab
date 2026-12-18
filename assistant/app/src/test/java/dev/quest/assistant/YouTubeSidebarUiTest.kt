package dev.quest.assistant

import dev.quest.assistant.YouTubeUi.Bounds
import dev.quest.assistant.YouTubeUi.Node
import dev.quest.assistant.YouTubeUi.Sidebar
import dev.quest.assistant.YouTubeUi.SidebarAction
import org.junit.Assert.*
import org.junit.Test

/** Redacted structural fixtures. Match the verified Quest sibling player and
 * direct heading. Exercise several possible recommendation control shapes. */
class YouTubeSidebarUiTest {
    private val player = listOf(
        Node(viewClass="android.widget.FrameLayout"),
        Node(parent=0,viewClass="android.view.ViewGroup"),
        Node(parent=0,id="player_ui_container",labels=listOf("Video player"),
            clickable=true,viewClass="android.view.ViewGroup")
    )
    private val sidebar = player + listOf(
        Node(parent=0,id="engagement_panel_top_level_container",collection=true,viewClass="android.widget.ScrollView"),
        Node(parent=3,id="video_title",labels=listOf("Current", "Details")),
        Node(parent=3,id="subscribe_button",labels=listOf("Subscribe"),clickable=true),
        Node(parent=3,id="panel2_content_section_list",collection=true,bounds=Bounds(40,100,320,420))
    )
    private fun row(name:String,top:Int) = Node(parent=6,id="video_title",labels=listOf(name),
        clickable=true,bounds=Bounds(40,top,320,top+100))
    private val rows = sidebar + listOf(
        Node(parent=6,id="video_card",clickable=true,bounds=Bounds(40,100,320,200)),
        row("Second",200),
        Node(parent=6,clickable=true,bounds=Bounds(40,300,320,400),
            labels=listOf("Third - 4 minutes, 2 seconds - Channel - 900 views - 3 days ago - Play video")),
        Node(parent=7,id="video_title",labels=listOf("First")),
        Node(parent=7,id="duration",labels=listOf("4:03"))
    )
    private fun plan(nodes:List<Node>, index:Int) = YouTubeUi(nodes).sidebar(YouTubeSidebar.Play(index))
    private fun replace(index:Int,node:Node)=rows.toMutableList().apply{this[index]=node}
    private val down = YouTubeSidebar.Scroll(true)

    @Test fun onlyTheIntendedVisibleRecommendationMayBeSelected() {
        for ((ordinal,title) in listOf("first","second","third").withIndex()) {
            val action=plan(rows,ordinal+1) as Sidebar.Ready
            assertEquals(SidebarAction.PLAY,action.action)
            assertEquals(title,action.title)
            assertEquals(ordinal+7,action.node)
            assertEquals("current",action.heading)
            assertFalse(YouTubeUi(rows).hasSelectedTitle(title))
        }
        for (n in listOf(-1,0,4,Int.MAX_VALUE)) assertTrue(plan(rows,n) is Sidebar.Missing)
        assertTrue(plan(rows+row("Offscreen",420),4) is Sidebar.Missing)
        assertTrue(plan(rows+row("Second",400),2) is Sidebar.Missing)
        assertTrue(plan(replace(8,row("Current",200)),2) is Sidebar.Missing)
        assertNotEquals(plan(rows,2),plan(replace(8,row("Changed",200)),2))
        assertNotEquals(plan(rows,2),plan(replace(10,rows[10].copy(labels=listOf("Another"))),2))
    }

    @Test fun useOnlyAUniqueSafeRowOrItsDedicatedThumbnail() {
        val noClick=replace(7,rows[7].copy(clickable=false))
        val thumbnail=Node(parent=7,id="video_thumbnail",clickable=true)
        assertEquals(12,(plan(noClick+thumbnail,1) as Sidebar.Ready).node)
        assertTrue(plan(noClick,1) is Sidebar.Missing)
        assertTrue(plan(rows+thumbnail,1) is Sidebar.Missing)
        assertTrue(plan(noClick+thumbnail.copy(id="overflow_menu"),1) is Sidebar.Missing)
        assertTrue(plan(rows+Node(parent=7,id="video_title",labels=listOf("Other")),1) is Sidebar.Missing)
        assertTrue(plan(rows+Node(parent=7,labels=listOf("Sponsored")),1) is Sidebar.Missing)
        for (bad in listOf("Subscribe","Ad","Sponsored","Rent","Buy now","Sign in","Promoted")) {
            val unsafe=replace(8,row(bad,200))
            assertTrue(bad,plan(unsafe,2) is Sidebar.Missing)
            assertTrue(bad,plan(unsafe,3) is Sidebar.Missing)
        }
        assertTrue(plan(replace(8,row("Unknown",200).copy(id="unknown")),2) is Sidebar.Missing)
    }

    @Test fun independentAdsMenusAndSectionHeadingsDoNotConsumeVideoOrdinals() {
        val mixed=sidebar+listOf(
            Node(parent=6,id="ad_card",clickable=true),
            row("One",100),
            Node(parent=6,id="overflow_menu",labels=listOf("More options"),clickable=true),
            Node(parent=6,id="section_header",labels=listOf("Up next"),clickable=true),
            Node(parent=6,labels=listOf("Sponsored"),clickable=true),
            row("Two",200),
            Node(parent=7,labels=listOf("Ad")),
            Node(parent=7,labels=listOf("Buy now"),clickable=true),
            Node(parent=7,id="video_title",labels=listOf("Promotion"),clickable=true))
        assertEquals(8,(plan(mixed,1) as Sidebar.Ready).node)
        assertEquals(12,(plan(mixed,2) as Sidebar.Ready).node)
        assertTrue(plan(mixed,3) is Sidebar.Missing)
        assertTrue(YouTubeUi(mixed).adVisible())
        assertFalse(YouTubeUi(mixed).playerAdVisible())
        assertTrue(YouTubeUi(mixed+Node(parent=2,labels=listOf("Ad"))).playerAdVisible())
        for (label in listOf("Ad","Ad 1 of 2","Skip ad","Advertisement"))
            assertTrue(plan(mixed+Node(parent=2,labels=listOf(label)),2) is Sidebar.Missing)
    }

    @Test fun ambiguousBadgesPurchasesAndUnknownMenusStillBlockSelection() {
        for (unknown in listOf(Node(parent=6,labels=listOf("Sponsored")),
            Node(parent=6,id="menu_button",labels=listOf("Buy now"),clickable=true),
            Node(parent=6,id="video_title",labels=listOf("More options"),clickable=true),
            Node(parent=6,id="unknown",labels=listOf("Menu"),clickable=true))) {
            val mixed=sidebar+row("One",100)+unknown+row("Two",200)
            assertTrue(plan(mixed,2) is Sidebar.Missing)
        }
    }

    @Test fun visibleOrderSurvivesRecyclingButOverlappingRowsAreAmbiguous() {
        val reordered=sidebar+row("Third",300)+row("First",100)+row("Second",200)
        assertEquals("first",(plan(reordered,1) as Sidebar.Ready).title)
        assertEquals(8,(plan(reordered,1) as Sidebar.Ready).node)
        assertEquals("third",(plan(reordered,3) as Sidebar.Ready).title)
        assertTrue(plan(reordered+row("Floating",170),1) is Sidebar.Missing)
        assertTrue(plan(reordered+row("Clipped",420),4) is Sidebar.Missing)
    }

    @Test fun noSearchGridOtherPanelSignInOrAdvertisingSurface() {
        for (other in listOf(player, sidebar, replace(6,rows[6].copy(id="results_recycler_view")),
            replace(6,rows[6].copy(parent=2)), replace(3,rows[3].copy(id="unknown")),
            replace(2,rows[2].copy(clickable=false)), rows+rows[6],rows+Node(parent=0),
            rows+Node(parent=3,editable=true),rows+Node(parent=3,password=true),
            rows+Node(parent=2,labels=listOf("Ad 1 of 2")))) {
            assertTrue(plan(other,1) is Sidebar.Missing)
            assertTrue(YouTubeUi(other).sidebar(down) is Sidebar.Missing)
        }
    }

    @Test fun closeUsesDismissOrVerifiedEmptyPlayerWithoutClickingCollapse() {
        fun close(nodes:List<Node>)=YouTubeUi(nodes).sidebar(YouTubeSidebar.Close)
        val collapse=Node(parent=3,id="close_button",labels=listOf("Collapse"),clickable=true)
        val fallback=close(rows+collapse) as Sidebar.Ready
        assertEquals(SidebarAction.PLAYER,fallback.action)
        assertEquals(2,fallback.node)
        assertEquals(SidebarAction.DISMISS,(close(replace(3,rows[3].copy(dismissible=true))) as Sidebar.Ready).action)
        assertEquals(SidebarAction.CLOSE,(close(rows+collapse.copy(labels=listOf("Close"))) as Sidebar.Ready).action)
        assertTrue(close(rows+collapse+Node(parent=2,labels=listOf("Pause"))) is Sidebar.Missing)
        assertTrue(close(player) is Sidebar.Missing)
        assertTrue(YouTubeUi(player).sidebarClosed("current"))
        assertFalse(YouTubeUi(rows).sidebarClosed("current"))
        assertFalse(YouTubeUi(listOf(Node())).sidebarClosed("current"))
    }

    @Test fun scrollBindsOnlyTheContentListAndRequiresDirectionalMovement() {
        fun view(offset:Int)=YouTubeUi(sidebar+row("One",100+offset)+row("Two",200+offset)+row("Three",300+offset))
        val original=view(0)
        val forward=original.sidebar(down) as Sidebar.Ready
        val back=original.sidebar(YouTubeSidebar.Scroll(false)) as Sidebar.Ready
        assertEquals(6,forward.node)
        assertEquals(6,back.node)
        assertEquals(SidebarAction.DOWN,forward.action)
        assertEquals(SidebarAction.UP,back.action)
        assertFalse(original.sidebarMoved(forward))
        assertTrue(view(-80).sidebarMoved(forward))
        assertFalse(view(80).sidebarMoved(forward))
        assertTrue(view(80).sidebarMoved(back))
        assertFalse(YouTubeUi(player).sidebarMoved(forward))
        assertFalse(YouTubeUi(sidebar+row("Different",100)).sidebarMoved(forward))
    }
}
