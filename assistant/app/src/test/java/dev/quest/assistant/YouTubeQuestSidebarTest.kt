package dev.quest.assistant

import dev.quest.assistant.YouTubeUi.Bounds
import dev.quest.assistant.YouTubeUi.Node
import dev.quest.assistant.YouTubeUi.Sidebar
import dev.quest.assistant.YouTubeUi.SidebarAction
import org.junit.Assert.*
import org.junit.Test

/** Redacted Quest recommendation layout. The first scroll moves the same
 * four cards up by 460 pixels and exposes four more. All text is synthetic. */
class YouTubeQuestSidebarTest {
    private val frame="android.widget.FrameLayout"
    private val group="android.view.ViewGroup"
    private val bare=listOf(
        Node(viewClass=frame),
        Node(parent=0,viewClass=group),
        Node(parent=0,viewClass=group,id="player_ui_container",clickable=true,
            labels=listOf("Video player"),bounds=Bounds(0,0,1286,1044))
    )
    private fun panel(scrolled:Boolean)=buildList {
        addAll(bare)
        add(Node(parent=0,id="engagement_panel_top_level_container",viewClass="android.widget.ScrollView",
            collection=true,scrollable=true,bounds=Bounds(1286,0,1856,1044)))
        if(!scrolled){
            add(Node(parent=3,id="video_title",labels=listOf("Playing"),clickable=true))
            add(Node(parent=3,id="close_button",labels=listOf("Close"),clickable=true))
            add(Node(parent=3,id="video_details",labels=listOf("Details")))
            add(Node(parent=3,id="comments",labels=listOf("Comments"),clickable=true))
        }
        val top=if(scrolled)124 else 584
        val count=if(scrolled)8 else 4
        val list=size
        add(Node(parent=3,id="panel2_content_section_list",collection=true,scrollable=true,
            viewClass="androidx.recyclerview.widget.RecyclerView",bounds=Bounds(1306,top,1836,1044)))
        repeat(count){i->
            val y=top+i*121
            add(Node(parent=list,viewClass=frame,clickable=true,bounds=Bounds(1306,y,1836,minOf(1044,y+121))))
        }
        val menus=mutableListOf<Int>()
        repeat(count){i->
            val row=list+i+1
            add(Node(parent=row,id="video_duration",labels=listOf("6:15")))
            add(Node(parent=row,id="video_title",labels=listOf("Clip ${i+1}")))
            add(Node(parent=row,id="video_byline",labels=listOf("Creator ${i+1}")))
            if(i%2==0)add(Node(parent=row,id="video_details",labels=listOf("100 views")))
            else add(Node(parent=row,id="badge_label1",labels=listOf("New")))
            menus.add(size)
            add(Node(parent=row,id="overflow_menu_trigger_area",clickable=true))
        }
        for(menu in menus)add(Node(parent=menu,id="overflow_menu_icon",labels=listOf("More options")))
    }

    private val before=YouTubeUi(panel(false))
    private val after=YouTubeUi(panel(true))
    private val down=YouTubeSidebar.Scroll(true)
    private val up=YouTubeSidebar.Scroll(false)

    @Test fun scrollingRevealsTheSixthRecommendationWithoutSwitchingLists() {
        val first=before.sidebar(down) as Sidebar.Ready
        assertEquals("playing",first.heading)
        assertEquals(8,first.node)
        assertEquals(4,first.rows.size)
        assertEquals(12,(before.sidebar(YouTubeSidebar.Play(4)) as Sidebar.Ready).node)
        assertTrue(before.sidebar(YouTubeSidebar.Play(6)) is Sidebar.Missing)
        assertTrue(after.sidebarMoved(first))
        assertFalse(after.sidebarMoved(before.sidebar(up) as Sidebar.Ready))
        val second=after.sidebar(up) as Sidebar.Ready
        assertEquals(4,second.node)
        assertEquals("",second.heading)
        assertNull(after.playerHeading())
        assertEquals(8,second.rows.size)
        assertTrue(before.sidebarMoved(second))
        val pick=after.sidebar(YouTubeSidebar.Play(6)) as Sidebar.Ready
        assertEquals(SidebarAction.PLAY,pick.action)
        assertEquals("clip 6",pick.title)
        assertEquals("creator 6",pick.rows[5].byline)
        assertEquals(10,pick.node)
    }

    @Test fun anEmptyPlayerCanDismissAScrolledPanelButAnOverlayCannot() {
        val close=YouTubeSidebar.Close
        val button=before.sidebar(close) as Sidebar.Ready
        assertEquals(SidebarAction.CLOSE,button.action)
        assertEquals(5,button.node)
        val player=after.sidebar(close) as Sidebar.Ready
        assertEquals(SidebarAction.PLAYER,player.action)
        assertEquals(2,player.node)
        assertFalse(after.sidebarClosed(player.heading))
        assertEquals(2,YouTubeUi(bare).hiddenPlayerReveal())
        assertTrue(YouTubeUi(bare).sidebarClosed(player.heading))
        val pause=Node(parent=2,clickable=true,labels=listOf("Pause"))
        assertTrue(YouTubeUi(panel(true)+pause).sidebar(close) is Sidebar.Missing)
        val controls=YouTubeUi(bare+pause+Node(parent=2,id="video_title",labels=listOf("Playing")))
        assertTrue(controls.sidebarClosed(player.heading))
        assertFalse(controls.sidebarClosed("changed"))
        assertFalse(YouTubeUi(bare+Node(parent=2,labels=listOf("Skip ad"))).sidebarClosed(""))
    }

    @Test fun noHeaderRequiresARealListAndAUsableRecommendation() {
        val full=panel(true)
        val blocked=listOf(full.take(4),full.take(5),full+full[4],
            full+Node(parent=3,editable=true),full+Node(parent=2,labels=listOf("Ad 1 of 2")),
            full+Node(parent=3,id="permissions_dialog"),
            full.map{if(it.parent==4)it.copy(clickable=false) else it})
        for(nodes in blocked)for(command in listOf(YouTubeSidebar.Close,down,YouTubeSidebar.Play(1)))
            assertTrue(YouTubeUi(nodes).sidebar(command) is Sidebar.Missing)
    }

    @Test fun bylineChangesAndUnsafeTilesDoNotBecomeScrollOrClickEvidence() {
        val replaced=panel(true).map{if(it.id=="video_byline")it.copy(labels=listOf("Replacement")) else it}
        assertFalse(YouTubeUi(replaced).sidebarMoved(before.sidebar(down) as Sidebar.Ready))
        val plan=YouTubeSidebar.Play(6)
        assertNotEquals(after.sidebar(plan),YouTubeUi(replaced).sidebar(plan))
        for(label in listOf("Sponsored","Buy now","Sign in")){
            val changed=panel(true)+Node(parent=10,id="badge_label1",labels=listOf(label))
            assertTrue(YouTubeUi(changed).sidebar(plan) is Sidebar.Missing)
        }
    }

    @Test fun originalSixthRequestCanScrollAndSelectOnce() {
        val seek=YouTubeSidebarSeek()
        val page=before.sidebar(down) as Sidebar.Ready
        val more=after.sidebar(down) as Sidebar.Ready
        assertEquals(YouTubeSidebar.Play(1),seek.next(1,page))
        assertEquals(down,seek.next(6,page))
        assertNull(seek.next(99,page))
        seek.scrolled(6,page)
        assertNull(seek.next(6,page))
        assertEquals(YouTubeSidebar.Play(6),seek.next(6,more))
        assertEquals("clip 6",(after.sidebar(requireNotNull(seek.next(6,more))) as Sidebar.Ready).title)
        assertNull(seek.next(6,more.copy(heading="wrong player")))
        for(bad in listOf(more.rows[0].copy(title=null),more.rows[0].copy(byline="another"),
            more.rows[0].copy(bounds=null),more.rows[1],more.rows[0].copy(title="replaced"))){
            assertNull(seek.next(6,more.copy(rows=listOf(bad)+more.rows.drop(1))))
        }
    }

    @Test fun displacedRowsAreCountedOnlyWithConsistentOverlap() {
        val seek=YouTubeSidebarSeek()
        val page=before.sidebar(down) as Sidebar.Ready
        val more=after.sidebar(down) as Sidebar.Ready
        seek.scrolled(6,page)
        val shifted=more.copy(rows=more.rows.drop(2))
        assertEquals(YouTubeSidebar.Play(4),seek.next(6,shifted))
        assertNull(seek.next(6,more.copy(rows=more.rows.drop(4))))
        assertNull(seek.next(6,more.copy(rows=more.rows.filterIndexed{i,_->i!=1})))
        assertNull(seek.next(6,more.copy(rows=more.rows.reversed())))
        assertNull(seek.next(6,more.copy(rows=more.rows.mapIndexed{i,r->if(i==5)r.copy(title="playing") else r})))
    }

    @Test fun upAfterTheFirstScrollBelongsToTheOuterPanel() {
        val up=YouTubeSidebar.Scroll(false)
        val checked=mutableListOf<Int>()
        val choice=after.sidebar(up){node,forward->
            checked.add(node)
            node==3&&!forward
        } as Sidebar.Ready
        assertEquals(listOf(4,3),checked)
        assertEquals(3,choice.node)
        assertEquals(SidebarAction.UP,choice.action)
        assertTrue(before.sidebarMoved(choice))
        assertFalse(after.sidebarMoved(choice))
        assertEquals(4,(after.sidebar(up){_,_->true} as Sidebar.Ready).node)
        assertNotEquals(choice,after.sidebar(up){_,_->true})
        assertTrue(after.sidebar(up){_,_->false} is Sidebar.Missing)
    }

    @Test fun scrollFallbackNeverTargetsOtherContainersOrChangesSelection() {
        assertEquals(3,(after.sidebar(down){node,forward->node==3&&forward} as Sidebar.Ready).node)
        assertTrue(after.sidebar(down){node,_->node==2} is Sidebar.Missing)
        val masked=YouTubeUi(panel(true)+Node(parent=2,labels=listOf("Ad 1 of 2")))
        assertTrue(masked.sidebar(down){_,_->true} is Sidebar.Missing)
        val play=YouTubeSidebar.Play(6)
        assertEquals(after.sidebar(play),after.sidebar(play){_,_->error("not a scroll")})
    }
}
