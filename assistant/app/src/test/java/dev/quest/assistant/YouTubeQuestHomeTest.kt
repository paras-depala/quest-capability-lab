package dev.quest.assistant

import dev.quest.assistant.YouTubeUi.Bounds
import dev.quest.assistant.YouTubeUi.Node
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class YouTubeQuestHomeTest {
    // Redacted Quest Home shape. The titles, metadata and tile sizes are synthetic.
    // Keep the accessibility service's breadth-first order, including the inner menus.
    private fun home(first:Int=1)=buildList {
        val group="android.view.ViewGroup"
        val pager="androidx.viewpager.widget.ViewPager"
        add(Node(viewClass="android.widget.FrameLayout"))
        listOf("menu_button","youtube_logo","switch_mode_button","search_tab_button","home_button").forEach {
            add(Node(parent=0,id=it,clickable=true,selected=it=="home_button"))
        }
        repeat(6){add(Node(parent=0))} // other navigation
        add(Node(parent=0,id="movie_sub_view_pager",viewClass=pager))
        add(Node(parent=0,id="home_sub_view_pager",viewClass=pager))
        add(Node(parent=0,id="view_pager",viewClass=pager,collection=true,scrollable=true))
        add(Node(parent=5,id="home_button_icon",labels=listOf("Home"),selected=true))
        add(Node(parent=14,id="main_panel_content",viewClass="androidx.recyclerview.widget.RecyclerView",
            collection=true,scrollable=true,bounds=Bounds(120,120,1826,1038)))
        val boxes=List(12){i->
            val x=120+i%4*426
            val y=120+i/4*306
            Bounds(x,y,x+410,y+290)
        }
        boxes.forEach { add(Node(parent=16,viewClass=group,bounds=it)) }
        boxes.forEachIndexed { i,box->
            val description="Video ${first+i} - 8 minutes, 31 seconds - Label - Channel - 7.2 K views - 1 year ago - Play video"
            add(Node(parent=17+i,viewClass=group,bounds=box,clickable=true,labels=listOf(description)))
        }
        boxes.forEachIndexed { i,box->add(Node(parent=29+i,viewClass=group,bounds=box)) }
        boxes.forEachIndexed { i,box->
            add(Node(parent=41+i,viewClass="android.widget.ImageView",clickable=true,labels=listOf("More options"),
                bounds=Bounds(box.right-32,box.bottom-32,box.right,box.bottom)))
        }
    }

    @Test fun sixthVideoUsesTheTileNotItsMenuOrASidebar() {
        val nodes=home()
        val view=YouTubeUi(nodes)
        val page=requireNotNull(view.browse())
        assertEquals((1..12).map{"Video $it" to "Channel"},page.identities)
        assertEquals(YouTubeBrowse.Choice.Ready(34,"Video 6"),YouTubeBrowse.Play(6).choose(page))
        assertTrue(view.sidebar(YouTubeSidebar.Play(6)) is YouTubeUi.Sidebar.Missing)
    }

    @Test fun scrollUsesTheMainContentRecyclerNotTheSurroundingPager() {
        val before=requireNotNull(YouTubeUi(home()).browse())
        assertEquals(YouTubeBrowse.Choice.Ready(16),YouTubeBrowse.Scroll(true).choose(before))
        val after=requireNotNull(YouTubeUi(home(first=5)).browse())
        assertTrue(after.movedFrom(before,true))
        assertEquals(YouTubeBrowse.Choice.Ready(34,"Video 10"),YouTubeBrowse.Play(6).choose(after))
    }
}
