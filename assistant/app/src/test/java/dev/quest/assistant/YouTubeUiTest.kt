package dev.quest.assistant

import dev.quest.assistant.YouTubeUi.Node
import dev.quest.assistant.YouTubeUi.Prompt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class YouTubeUiTest {
    private val search = MediaRequest(MediaApp.YOUTUBE, "solar system", play = false, topic = false)
    private val topic = search.copy(play = true, topic = true)
    private val title = "Every Planet From Our Solar System Explained in 20 Minutes"
    private val signInPanel = listOf(
        Node(),
        Node(parent = 0, labels = listOf("Close"), clickable = true),
        Node(parent = 0),
        Node(parent = 2, labels = listOf("Do more with YouTube")),
        Node(parent = 2, labels = listOf("Sign in now to watch your movies and shows")),
        Node(parent = 2, labels = listOf("Sign in"), clickable = true),
        Node(parent = 2, labels = listOf("Close"), clickable = true)
    )

    @Test fun onlyClosesTheRecognizedYouTubeInvitation() {
        assertEquals(Prompt.Close(6), YouTubeUi(signInPanel).prompt())
        val platformDismiss = signInPanel.take(6).toMutableList().apply { this[2] = this[2].copy(dismissible = true) }
        assertEquals(Prompt.Close(2, dismissAction = true), YouTubeUi(platformDismiss).prompt())
        val namedCloseIcon = signInPanel.take(6) + Node(parent = 2, id = "com.youtube:id/closeButton", clickable = true)
        assertEquals(Prompt.Close(6), YouTubeUi(namedCloseIcon).prompt())
    }

    @Test fun canCloseAnInvitationWhenTheIconLabelAndClickActionAreOnDifferentNodes() {
        val wrappedClose = signInPanel.take(6) + listOf(
            Node(parent = 2, clickable = true),
            Node(parent = 6, labels = listOf("×"))
        )
        assertEquals(Prompt.Close(6), YouTubeUi(wrappedClose).prompt())
        val actionOutsidePanel = signInPanel.take(6).toMutableList().apply {
            this[2] = this[2].copy(clickable = true)
            add(Node(parent = 2, labels = listOf("Close")))
        }
        assertEquals(Prompt.Blocked, YouTubeUi(actionOutsidePanel).prompt())
        val signInButtonWithIcon = signInPanel.take(6) + Node(parent = 5, labels = listOf("Close"))
        assertEquals(Prompt.Blocked, YouTubeUi(signInButtonWithIcon).prompt())
    }

    @Test fun refusesAmbiguousControlsAndSensitiveOrUnknownPrompts() {
        assertEquals(Prompt.Blocked, YouTubeUi(signInPanel.take(6)).prompt())
        assertEquals(Prompt.Blocked, YouTubeUi(signInPanel + Node(parent = 2, labels = listOf("Dismiss"), clickable = true)).prompt())
        assertEquals(Prompt.Blocked, YouTubeUi(signInPanel + Node(parent = 2, password = true)).prompt())
        assertEquals(Prompt.Blocked, YouTubeUi(signInPanel + Node(parent = 2, labels = listOf("Subscribe now"))).prompt())
        val unknown = listOf(Node(), Node(parent = 0, labels = listOf("Verify your age")), Node(parent = 0, labels = listOf("Close"), clickable = true))
        assertEquals(Prompt.Absent, YouTubeUi(unknown).prompt())
    }

    @Test fun searchUsesDisplayedTitlesAndSiblingDurationWithoutASelectionAction() {
        val grid = listOf(
            Node(collection = true), Node(parent = 0), Node(parent = 1, labels = listOf(title)),
            Node(parent = 1, labels = listOf("20:29"))
        )
        assertEquals(listOf(title), YouTubeUi(grid).videos(search).map { it.title })
        assertNull(YouTubeUi(grid).videos(search).single().click)
        val clickableCard = grid.toMutableList().apply { this[1] = this[1].copy(clickable = true) }
        assertEquals(1, YouTubeUi(clickableCard).videos(topic).single().click)
        val thumbnail = grid + Node(parent = 1, id = "com.youtube:id/video_thumbnail", clickable = true)
        assertEquals(4, YouTubeUi(thumbnail).videos(topic).single().click)
    }

    @Test fun recognizesACombinedCardLabelOnlyWithStructuredVideoMetadata() {
        val card = Node(parent = 0, labels = listOf("$title • 20:29 • Example channel"), clickable = true)
        val grid = listOf(Node(collection = true), card)
        val exact = topic.copy(query = title, topic = false)
        assertEquals(listOf(YouTubeUi.Video(title, 1, 1)), YouTubeUi(grid).videos(exact))
        assertTrue(YouTubeUi(listOf(card)).hasSelectedTitle(title))
        val suggestion = card.copy(id = "app:id/query_suggestion")
        val ad = card.copy(labels = card.labels + "Sponsored")
        val noDuration = card.copy(labels = listOf("$title • Example channel"))
        for (rejected in listOf(suggestion, ad, noDuration)) {
            assertTrue(YouTubeUi(listOf(grid.first(), rejected)).videos(exact).isEmpty())
        }
    }

    @Test fun resultMatchingIsScopedToTheCardAndExactTitleWhenRequested() {
        val grid = listOf(
            Node(collection = true), Node(parent = 0),
            Node(parent = 1, labels = listOf(title), id = "com.youtube:id/video_title", clickable = true),
            Node(parent = 1, labels = listOf("Sponsored")),
            Node(parent = 0), Node(parent = 4, labels = listOf("A Solar System Tour")),
            Node(parent = 4, labels = listOf("12:10")), Node(parent = 4, labels = listOf("More actions"), clickable = true)
        )
        assertEquals(listOf("A Solar System Tour"), YouTubeUi(grid).videos(topic).map { it.title })
        assertNull(YouTubeUi(grid).videos(topic).single().click)
        assertTrue(YouTubeUi(grid).videos(topic.copy(topic = false)).isEmpty())
        val loose = listOf(Node(collection = true), Node(parent = 0, labels = listOf(title)), Node(parent = 0, labels = listOf("20:29")))
        assertTrue(YouTubeUi(loose).videos(topic).isEmpty())
    }

    @Test fun questResultsGridExposesATitleAndPlayActionInOneDescription() {
        val exactTitle="Solar System - A Planet Tour"
        val metadata="8 minutes, 31 seconds - Example Channel - Example - 1.4 M views - 2 years ago - play video"
        val grid=Node(collection = true, id = "com.google.android.apps.youtube.vr.oculus:id/results_recycler_view")
        val card=Node(parent = 0, labels = listOf("$exactTitle - $metadata"), clickable = true)
        val decoy=Node(parent = 0, labels = listOf("$exactTitle - $metadata","Sponsored"),clickable = true)
        val adapter=YouTubeUi(listOf(grid,card,decoy))
        assertEquals(listOf(YouTubeUi.Video(exactTitle,1,1)),adapter.videos(topic.copy(query=exactTitle,topic=false)))
        assertFalse(adapter.hasSelectedTitle(exactTitle))
        assertTrue(YouTubeUi(listOf(grid,card,Node(labels=listOf(exactTitle)))).hasSelectedTitle(exactTitle))
        assertTrue(YouTubeUi(listOf(grid.copy(id="other_results"),card)).videos(topic).isEmpty())
    }

    @Test fun questCompositeDescriptionsStillRequireVideoMetadataAndRejectPromotions() {
        val grid=Node(collection=true,id="results_recycler_view")
        val bare=Node(parent=0,labels=listOf("Solar System Tour - Example - play video"),clickable=true)
        val ad=Node(parent=0,labels=listOf("Solar System Tour - 4 minutes, 2 seconds - Sponsored - 900 views - 3 days ago - play video"),
            clickable=true)
        assertTrue(YouTubeUi(listOf(grid,bare,ad)).videos(topic).isEmpty())
    }

    @Test fun playerTitleMustMatchAndAdvertisementControlsInvalidateIt() {
        val player = listOf(Node(labels = listOf(title)), Node(labels = listOf("Pause"), clickable = true))
        assertTrue(YouTubeUi(player).hasSelectedTitle(title))
        assertFalse(YouTubeUi(player).hasSelectedTitle("Another title"))
        assertFalse(YouTubeUi(player + Node(labels = listOf("Ad 1 of 2"))).hasSelectedTitle(title))
    }

    @Test fun onlyRevealTheVerifiedPlayerBesideAnEngagementPanel(){
        val target="com.google.android.apps.youtube.vr.oculus"
        val surface=listOf(Node(viewClass="android.widget.FrameLayout"),Node(parent=0,viewClass="android.view.ViewGroup"),
            Node(parent=0,id="player_ui_container",labels=listOf("Video player"),clickable=true,viewClass="android.view.ViewGroup"))
        val panel=Node(parent=0,id="engagement_panel_top_level_container",viewClass="android.widget.ScrollView",collection=true)
        val open=surface+panel+Node(parent=3,id="video_title",labels=listOf(title))+
            Node(parent=3,id="subscribe_button",clickable=true)+Node(parent=3,labels=listOf("Play"),clickable=true)
        fun reveal(ns:List<Node>)=YouTubeUi(ns).controlReveal(target,false)
        assertEquals(2,reveal(open))
        assertTrue(YouTubeUi(open).inEngagementPanel(6))
        assertFalse(YouTubeUi(open).inEngagementPanel(2))
        assertNull(YouTubeUi(open).controlReveal(target,true))
        assertNull(YouTubeUi(open).controlReveal(target,false,sidebarDismissed=true))
        assertEquals(2,YouTubeUi(surface).controlReveal(target,false,sidebarDismissed=true))
        assertNull(YouTubeUi(surface).controlReveal(target,true,sidebarDismissed=true))
        assertNull(reveal(open+Node(parent=2,labels=listOf("Pause"),clickable=true)))
        assertNull(reveal(open+Node(parent=3,labels=listOf("Ad 1 of 2"))))
        assertNull(reveal(open+Node(parent=3,editable=true)))
        assertNull(reveal(open+Node(parent=0)))
        assertNull(reveal(open.toMutableList().apply{this[3]=panel.copy(id="different_panel")}))
    }

    @Test fun questSiblingPlayerAndTwoLabelsShareOneActionOnlyInTheVerifiedWindow(){
        val player=listOf(Node(viewClass="android.widget.FrameLayout"),Node(parent=0,viewClass="android.view.ViewGroup"),
            Node(parent=0,id="player_ui_container",labels=listOf("Video player"),clickable=true,viewClass="android.view.ViewGroup"))
        assertEquals(2,YouTubeUi(player).hiddenPlayerReveal())
        assertNull(YouTubeUi(player.toMutableList().apply{this[1]=this[1].copy(clickable=true)}).hiddenPlayerReveal())
        val button=Node(parent=2,id="skip_ad_button_container",clickable=true)
        val ad=player+button+Node(parent=3,labels=listOf("Skip"))+Node(parent=3,labels=listOf("Skip ad"))
        assertNull(YouTubeUi(ad).hiddenPlayerReveal())
        assertNull(YouTubeUi(ad).skipAd(title))
        assertEquals(3,YouTubeUi(ad).skipAd(title,true))
        assertEquals(3,YouTubeUi(ad+Node(id="video_title",labels=listOf(title))).skipAd(title))
        assertNull(YouTubeUi(ad+Node(id="video_title",labels=listOf("another video"))).skipAd(title,true))
        assertNull(YouTubeUi(ad.toMutableList().apply{this[3]=button.copy(enabled=false)}).skipAd(title,true))
        assertNull(YouTubeUi(ad.dropLast(1)+Node(parent=3,labels=listOf("Skip in 5"))).skipAd(title,true))
        assertNull(YouTubeUi(ad+Node(parent=3,labels=listOf("Buy"))).skipAd(title,true))
    }

    @Test fun skipRequiresAnEnabledUnambiguousAdActionOnTheRequestedPlayer() {
        val ad = listOf(Node(id="video_title",labels=listOf(title)),Node(labels=listOf("Ad 1 of 2")))
        val skip = Node(clickable=true,labels=listOf("Skip ads"))
        assertEquals(2,YouTubeUi(ad+skip).skipAd(title))
        assertEquals(2,YouTubeUi(ad+skip.copy(labels=listOf("Skip"))).skipAd(title))
        assertEquals(2,YouTubeUi(ad+Node(clickable=true)+Node(parent=2,labels=listOf("Skip ad"))).skipAd(title))
        assertNull(YouTubeUi(ad+skip).skipAd("other title"))
        assertNull(YouTubeUi(ad+skip+skip).skipAd(title))
        assertNull(YouTubeUi(ad+skip.copy(enabled=false)).skipAd(title))
        assertNull(YouTubeUi(ad+skip+Node(password=true)).skipAd(title))
        assertNull(YouTubeUi(ad+skip+Node(collection=true)).skipAd(title))
        assertNull(YouTubeUi(ad+skip.copy(id="player_ui_container")).skipAd(title))
        for(label in listOf("Skip in 5","Skip intro","Skip to next","Visit advertiser","Buy","Next"))
            assertNull(YouTubeUi(ad+skip.copy(labels=listOf(label))).skipAd(title))
        assertNull(YouTubeUi(ad.take(1)+skip.copy(labels=listOf("Skip"))).skipAd(title))
    }

    @Test fun changingControlsOnlyAllowOneFreshObservationBeforeDispatch(){
        val vr="com.google.android.apps.youtube.vr.oculus"
        val hidden=listOf(Node(),Node(parent=0),Node(parent=1,id="player_ui_container",
            labels=listOf("Video player"),clickable=true))
        val title=Node(id="video_title",labels=listOf("Current"))
        val visible=YouTubeUi(listOf(title,Node(labels=listOf("Pause"),clickable=true)))
        val prior=visible.playerHeading()
        fun retry(nodes:List<Node>,remaining:Long=4500,used:Boolean=false,clicked:Boolean=false)=
            YouTubeUi(nodes).canReobserve(vr,prior,remaining,used,clicked)
        assertTrue(retry(hidden))
        assertTrue(retry(listOf(title,Node(labels=listOf("Resume")))))
        assertFalse(retry(hidden,used=true))
        assertFalse(retry(hidden,clicked=true))
        assertFalse(retry(hidden,remaining=100))
        assertFalse(retry(hidden+Node(labels=listOf("Ad 1 of 2"))))
        assertFalse(retry(listOf(title.copy(labels=listOf("Changed")))))
        assertFalse(retry(listOf(title,Node(password=true))))
        assertFalse(retry(listOf(title,Node(editable=true))))
        assertFalse(retry(emptyList()))
        assertFalse(YouTubeUi(hidden).canReobserve("other",prior,5000,false,false))
    }

    @Test fun playbackControlRevealsOnlyOnceAndNeverOnAnAdOrAnotherPackage() {
        val target = "com.google.android.apps.youtube.vr.oculus"
        val nodes = listOf(Node(), Node(parent = 0), Node(parent = 1,
            id = "$target:id/player_ui_container", labels = listOf("Video player"), clickable = true))
        assertEquals(2, YouTubeUi(nodes).controlReveal(target, false))
        assertNull(YouTubeUi(nodes).controlReveal(target, true))
        assertNull(YouTubeUi(nodes).controlReveal("com.google.android.youtube", false))
        assertNull(YouTubeUi(nodes + Node(labels = listOf("Ad 1 of 2"))).controlReveal(target, false))
        assertNull(YouTubeUi(nodes + Node(labels = listOf("Pause"))).controlReveal(target, false))
    }

    @Test fun questCanRevealOnlyTheUnobstructedHiddenPlayer() {
        val root = Node()
        val wrapper = Node(parent = 0)
        val player = Node(parent = 1, id = "com.google.android.apps.youtube.vr.oculus:id/player_ui_container",
            labels = listOf("Video player"), clickable = true)
        val hidden = listOf(root, wrapper, player)
        assertEquals(2, YouTubeUi(hidden).hiddenPlayerReveal())
        assertNull(YouTubeUi(hidden + Node(parent = 2, labels = listOf("Pause video"), clickable = true)).hiddenPlayerReveal())
        assertNull(YouTubeUi(listOf(root, wrapper.copy(labels = listOf("Ad 1 of 2")), player)).hiddenPlayerReveal())
        assertNull(YouTubeUi(listOf(root, wrapper, player.copy(parent = 0))).hiddenPlayerReveal())
        assertNull(YouTubeUi(listOf(root, wrapper, player.copy(labels = listOf("Sign in")))).hiddenPlayerReveal())
        assertNull(YouTubeUi(listOf(root, wrapper, player.copy(clickable = false))).hiddenPlayerReveal())
    }
}
