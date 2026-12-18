package dev.quest.assistant

import dev.quest.assistant.YouTubeUi.Bounds
import dev.quest.assistant.YouTubeUi.Node
import org.junit.Assert.*
import org.junit.Test

class YouTubeBrowseUiTest {
    private val home=Node(collection=true,scrollable=true,viewClass="androidx.recyclerview.widget.RecyclerView",
        bounds=Bounds(0,0,600,300))
    private val search=home.copy(id="results_recycler_view")
    private fun tile(name:String,x:Int,y:Int,parent:Int=0,by:String="Channel")=
        Node(parent=parent,clickable=true,bounds=Bounds(x,y,x+180,y+95),
            labels=listOf("$name - 8 minutes, 31 seconds - $by - 1.4 M views - 2 years ago - Play video"))
    private fun six(list:Node)=listOf(list,tile("Six",400,100),tile("Two",200,0),tile("Three",400,0),
        tile("Five",200,100),tile("Four",0,100),tile("One",0,1))

    @Test fun aFreshUnverifiedSearchCanStillOfferSixVisibleCards() {
        val view=YouTubeUi(six(search)+Node(id="search_input_field",editable=true,labels=listOf("unmatched term")))
        assertFalse(view.searchMatches("unmatched term"))
        val page=requireNotNull(view.browse())
        assertTrue(page.results)
        assertEquals(view.grid(),page.videos)
        assertEquals(listOf("One","Two","Three","Four","Five","Six"),page.videos.map{it.title})
        assertEquals(6,page.videos.first().click)
        assertEquals("One" to "Channel",page.identities.first())
        assertEquals(0,page.scroll)
        assertNotEquals(page,YouTubeUi(six(search)+Node(id="search_input_field",editable=true,labels=listOf("new"))).browse())
    }

    @Test fun aVerifiedSearchListMaySitInASearchContainer() {
        val container=Node(id="search_results_container",viewClass="android.widget.ScrollView",
            collection=true,scrollable=true)
        val list=listOf(container,search.copy(parent=0,scrollable=false),tile("First",0,0,1))
        val page=requireNotNull(YouTubeUi(list).browse())
        assertTrue(page.results)
        assertEquals(0,page.scroll)
        assertNull(YouTubeUi(list.toMutableList().apply{this[0]=container.copy(id="search_suggestions")}).browse())
    }

    @Test fun compactHomeMetadataCannotVerifySearch() {
        val card=tile("Example",0,0).copy(labels=listOf("Example - 9:07 - Channel - 3.5 K views - Play video"))
        val view=YouTubeUi(listOf(home,card))
        assertEquals(listOf("Example" to "Channel"),view.browse()?.identities)
        assertTrue(YouTubeUi(listOf(search,card)).grid().isEmpty())
        assertNull(YouTubeUi(listOf(home,card.copy(labels=listOf("Example - Channel - Play video")))).browse())
        assertNull(YouTubeUi(listOf(home,card.copy(labels=listOf("Example - 9:07 - Sponsored - 12 views - Play video")))).browse())
    }

    @Test fun anUnnamedHomeRecyclerIsNotSearchOrPlaybackEvidence() {
        val view=YouTubeUi(six(home))
        val page=requireNotNull(view.browse())
        assertFalse(page.results)
        assertEquals(0,page.scroll)
        assertEquals(listOf(6,2,3,5,4,1),page.videos.map{it.click})
        assertTrue(view.grid().isEmpty())
        assertFalse(view.searchMatches("one"))
        assertFalse(view.hasSelectedTitle("One"))
        val changed=six(home).toMutableList().apply{this[6]=tile("One",0,1,by="Other")}
        assertNotEquals(page,YouTubeUi(changed).browse())
    }

    @Test fun offscreenAdsAndUtilityControlsDoNotConsumeVideoNumbers() {
        val list=listOf(home,tile("One",0,0),tile("Sponsored",200,0),tile("Promoted",400,0),
            tile("Two",0,100),tile("Offscreen",0,300),tile("Hidden",0,-110),
            Node(parent=0,id="more_options_button",labels=listOf("More"),clickable=true),
            tile("Checkout",200,100),tile("Offer",400,100),Node(parent=9,labels=listOf("Buy now")))
        val page=requireNotNull(YouTubeUi(list).browse())
        assertEquals(listOf("One","Two"),page.videos.map{it.title})
        assertEquals(4,page.videos[1].click)
        assertNull(YouTubeUi(list+tile("Overlapping",0,0)).browse())
        assertNull(YouTubeUi(list+tile("Missing geometry",200,200).copy(bounds=null)).browse())
    }

    @Test fun onlyAProvenVisualCardCanOwnASeparateTitleAndDuration() {
        val list=listOf(home,Node(parent=0,id="video_card",clickable=true),
            Node(parent=1,id="video_title",labels=listOf("Example")),Node(parent=1,labels=listOf("12:42")),
            Node(parent=1,id="channel_name",labels=listOf("Science")))
        assertEquals(listOf("Example" to "Science"),YouTubeUi(list).browse()?.identities)
        assertNull(YouTubeUi(list.take(3)).browse())
        assertNull(YouTubeUi(list+Node(parent=1,labels=listOf("Sponsored"))).browse())
        assertNull(YouTubeUi(list.toMutableList().apply{this[1]=this[1].copy(id="unknown")}).browse())
    }

    @Test fun aCardMayOwnTheTitleWhileItsThumbnailOwnsTheClick() {
        val list=listOf(home,Node(parent=0,id="video_card"),Node(parent=1,id="video_title",labels=listOf("Demo")),
            Node(parent=1,labels=listOf("01:23")),Node(parent=1,id="video_thumbnail",clickable=true))
        val page=requireNotNull(YouTubeUi(list).browse())
        assertEquals(1,page.videos.single().card)
        assertEquals(YouTubeBrowse.Choice.Ready(4,"Demo"),YouTubeBrowse.Play(1).choose(page))
        assertNull(YouTubeUi(list+list.last()).browse())
        assertNull(YouTubeUi(list.dropLast(1)+list.last().copy(id="more_options")).browse())
    }

    @Test fun playerSidebarPromptsAndUnrelatedCollectionsAreNeverHome() {
        for(blocker in listOf(Node(id="player_ui_container"),Node(id="engagement_panel_top_level_container"),
            Node(id="panel2_content_section_list"),Node(password=true),Node(editable=true),Node(labels=listOf("Ad 1 of 2")))){
            assertNull(YouTubeUi(six(home)+blocker).browse())
            assertNull(YouTubeUi(six(search)+blocker).browse())
        }
        for(other in listOf("search_suggestions","queue","comments","library","history","dialog","other_results"))
            assertNull(other,YouTubeUi(six(home.copy(id=other))).browse())
        assertNull(YouTubeUi(six(home)+home+tile("Other feed",0,200,parent=7)).browse())
        assertNull(YouTubeUi(six(home)+Node(labels=listOf("Do more with YouTube"))+Node(labels=listOf("Sign in"))).browse())
    }

    @Test fun scrollTracksTheSharedVerticalAncestorAndTheActualDirection() {
        val strip=Node(parent=0,id="home_row")
        fun page(y:Int,owner:Node=home)=requireNotNull(YouTubeUi(listOf(owner,strip,
            tile("One",0,y,1),tile("Two",200,y,1),tile("Three",0,y+100,1))).browse())
        val start=page(0)
        assertEquals(0,start.scroll)
        assertNull(page(0,home.copy(scrollable=false)).scroll)
        assertFalse(start.movedFrom(start,true))
        assertTrue(page(-35).movedFrom(start,true))
        assertFalse(page(-35).movedFrom(start,false))
        assertTrue(page(30).movedFrom(start,false))
        assertFalse(page(30).movedFrom(start,true))
        assertFalse(page(-35,home.copy(id="another_feed")).movedFrom(start,true))
        val other=requireNotNull(YouTubeUi(listOf(home,tile("Replacement",0,0))).browse())
        assertTrue(other.changedFrom(start))
        assertFalse(other.movedFrom(start,true))
    }

    @Test fun selectedNavigationAndHorizontalShelvesAreScopedToTheVisibleFeed() {
        val tab=Node(id="navigation_tab",labels=listOf("Home, selected"),selected=true)
        val surface=six(home)+tab
        assertNotNull(YouTubeUi(surface).browse())
        assertNotNull(YouTubeUi(surface+tab.copy(labels=listOf("Library"),selected=false)).browse())
        for (name in listOf("History","Subscriptions","Library tab, selected","Search","Unknown destination"))
            assertNull(name,YouTubeUi(surface+tab.copy(labels=listOf(name))).browse())
        val rail=home.copy(parent=0,id="horizontal_carousel")
        val mixed=surface+rail+tile("Shelf item",0,220,8)
        val page=requireNotNull(YouTubeUi(mixed).browse())
        assertEquals(0,page.scroll)
        assertEquals(6,page.videos.size)
        assertNull(YouTubeUi(listOf(home,rail,tile("Only shelf item",0,0,1))).browse())
        assertNull(YouTubeUi(listOf(home,Node(parent=0),tile("Unmarked child",0,0,1),
            Node(parent=1,labels=listOf("Sponsored")))).browse())
    }
}
