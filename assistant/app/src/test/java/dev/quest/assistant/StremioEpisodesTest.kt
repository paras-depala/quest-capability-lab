package dev.quest.assistant

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import dev.quest.assistant.StremioStreamScan.Step
import java.time.Instant

class StremioEpisodesTest {
    private val first = StremioEpisode(EpisodeNumber(1, 1), "Pilot")
    private val second = StremioEpisode(EpisodeNumber(1, 2), "Second")
    private val nextSeason = StremioEpisode(EpisodeNumber(2, 1), "New season")

    @Test fun exactAndNextUseTypedRequestsWithoutPuttingEpisodeWordsInTheTitle() {
        for (text in listOf("Play Breaking Bad season one episode one on Stremio",
            "Play Breaking Bad season 1 episode 1 on Stremio", "Play Breaking Bad S01E01 on Stremio")) {
            val request = MediaRules.parse(text)!!
            assertEquals("Breaking Bad", request.query)
            assertEquals(EpisodeSelection.Exact(first.number), request.episode)
        }
        assertEquals(EpisodeSelection.Next, MediaRules.parse("Play the next episode")?.episode)
        assertEquals(EpisodeSelection.Incomplete, MediaRules.parse("Play Breaking Bad season 1 on Stremio")?.episode)
        assertNull(MediaRules.parse("Search Stremio for Breaking Bad")?.episode)
    }

    @Test fun exactStremio2DRequestsAcceptSpokenPunctuationAndAnEpisodeTitle() {
        val request=MediaRules.parse("Hey Assistant, play Breaking Bad, Season 1, Episode 1 (“Pilot”) in Stremio 2D.")!!
        assertEquals("Breaking Bad",request.query)
        assertEquals(EpisodeSelection.Exact(first.number),request.episode)
        assertTrue(request.stremio2DOnly)
        assertFalse(MediaRules.parse("Play Breaking Bad season 1 episode 1 on Stremio")!!.stremio2DOnly)
        assertNull(MediaRules.parse("Don't play Breaking Bad season 1 episode 1 in Stremio 2D"))
    }

    @Test fun liveCatalogueRedirectMustKeepTheSameSeriesOnTheExactHttpsHost() {
        val path = "/meta/series/tt1234567.json"
        val live = "https://cinemeta-live.strem.io"
        assertTrue(StremioCatalog.liveMetadataRedirect(path, live + path))
        assertFalse(StremioCatalog.liveMetadataRedirect(path, null))
        assertFalse(StremioCatalog.liveMetadataRedirect(path, live + "/meta/series/tt7654321.json"))
        assertFalse(StremioCatalog.liveMetadataRedirect(path, "$live.example.com$path"))
        assertFalse(StremioCatalog.liveMetadataRedirect(path, "http://cinemeta-live.strem.io$path"))
        assertFalse(StremioCatalog.liveMetadataRedirect(path, "$live$path?extra=1"))
        assertFalse(StremioCatalog.liveMetadataRedirect("/catalog/search", "$live/catalog/search"))
    }

    @Test fun sameNameSeriesNeedUniqueReleasedEpisodeEvidence() {
        val ids = listOf("tt1111111", "tt2222222", "tt3333333")
        val number = EpisodeNumber(3, 2)
        fun record(id: String, season: Int) = JSONObject().put("meta", JSONObject()
            .put("id", id).put("name", "Example").put("type", "series")
            .put("videos", org.json.JSONArray().put(JSONObject().put("id", "$id:$season:2")
                .put("season", season).put("episode", 2))))
        val found = StremioCatalog.resolve("Example", ids, number, { false }) { id ->
            when (id) {
                ids[0] -> record(id, 1)
                ids[1] -> JSONObject()
                else -> record(id, 3)
            }
        }
        assertEquals(ids.last(), (found as StremioCatalog.Match.Found).series.id)
        assertEquals(StremioCatalog.Match.Ambiguous,
            StremioCatalog.resolve("Example", ids, number, { false }) { record(it, 3) })
        assertEquals(StremioCatalog.Match.Ambiguous,
            StremioCatalog.resolve("Example", ids, null, { false }) { error("No episode specified") })
        assertEquals(StremioCatalog.Match.Unavailable,
            StremioCatalog.resolve("Example", ids, number, { false }) {
                if (it == ids.first()) record(it, 3) else JSONObject().put("error", true)
            })
        var reads = 0
        assertEquals(StremioCatalog.Match.Unavailable,
            StremioCatalog.resolve("Example", ids, number, { reads > 0 }) { reads++; record(it, 3) })
        assertEquals(1, reads)
    }

    @Test fun playbackCheckKeepsDispatchAndObservedPlaybackSeparate() {
        val check=StremioPlaybackCheck("com.stremio.twod","2.1.5")
        check.link="dispatched"
        check.activeWindow=true
        check.episodeCandidates=2
        check.episodeClickAttempted=true
        check.streamClickAccepted=true
        val report=check.json()
        assertTrue(report.getBoolean("episode_click_attempted"))
        assertFalse(report.getBoolean("episode_click_accepted"))
        assertEquals(2,report.getInt("maximum_episode_action_candidates_seen"))
        assertTrue(report.getBoolean("stream_click_accepted"))
        assertFalse(report.getBoolean("playback_observed"))
        assertFalse(report.has("title"))
        assertFalse(report.has("stream_url"))
    }

    @Test fun catalogueOrderCanAdvanceAcrossSeasonsWithoutAssumingAnUnknownEpisodeWasWatched() {
        val episodes = listOf(nextSeason, first, second)
        assertEquals(nextSeason, StremioEpisodeRules.next(episodes, second.number))
        assertNull(StremioEpisodeRules.next(episodes, nextSeason.number))
        val earlierUnknown = mapOf(second.number to StremioEpisodeRules.WatchStatus.WATCHED)
        assertEquals(first, StremioEpisodeRules.firstNotKnownWatched(episodes,earlierUnknown))
        assertEquals(nextSeason, StremioEpisodeRules.firstNotKnownWatched(episodes,
            earlierUnknown + (first.number to StremioEpisodeRules.WatchStatus.WATCHED)))
        assertNull(StremioEpisodeRules.watchStatus(listOf("Completed", "Play")))
        assertNull(StremioEpisodeRules.watchStatus(listOf("Watched", "Mark as watched")))
        assertEquals(StremioEpisodeRules.WatchStatus.UNWATCHED,StremioEpisodeRules.watchStatus(listOf("Mark as watched")))
    }

    @Test fun intentUsesTheEpisodeIdAndNeverRequestsAutoplay() {
        assertEquals("stremio:///detail/series/tt0903747/tt0903747:1:1",
            StremioEpisodeRules.detailUri("tt0903747",first.number))
        assertNull(StremioEpisodeRules.detailUri("invalid/tt0903747",first.number))
        assertEquals(first.number,StremioEpisodeRules.episodeNumber("Breaking Bad S01E01 · Pilot"))
        assertNull(StremioEpisodeRules.episodeNumber("Season 1"))
    }

    @Test fun visibleStreamRankingPrefersResolutionThenSeedCountAndLeavesTiesUnresolved() {
        val goodHd = StremioEpisodeRules.streamRank(listOf("1080p", "1,234 seeders"))
        assertEquals(StremioEpisodeRules.StreamRank(1234,1080), goodHd)
        val good4k = StremioEpisodeRules.streamRank(listOf("4K", "👤 1234"))!!
        val slow4k = StremioEpisodeRules.streamRank(listOf("4K", "12 seeders"))!!
        assertEquals(1, StremioEpisodeRules.compareStreams(listOf(requireNotNull(goodHd),good4k,slow4k)).winner)
        assertEquals(1, StremioEpisodeRules.compareStreams(listOf(goodHd,slow4k)).winner)
        assertEquals(1, StremioEpisodeRules.compareStreams(listOf(slow4k,good4k)).winner)
        assertEquals(StremioEpisodeRules.StreamRank(61,2160),
            StremioEpisodeRules.streamRank(listOf("Provider 4K", "👥", "61   8 GB")))
        assertEquals(StremioEpisodeRules.streamKey(listOf("Provider 4K", "👥 61")),
            StremioEpisodeRules.streamKey(listOf("Provider 4K", "👥 60")))
        assertNull(StremioEpisodeRules.compareStreams(listOf(good4k,good4k)).winner)
        assertNull(StremioEpisodeRules.compareStreams(listOf(StremioEpisodeRules.StreamRank(900,null))).winner)
        assertNull(StremioEpisodeRules.streamRank(listOf("4K • Rent • 90 seeders")))
        assertNull(StremioEpisodeRules.streamRank(listOf("1080p • 40 seeders", "4K • 90 seeders")))
    }

    @Test fun omittedSeedsDoNotOutrankReportedSeedsOrHideATie() {
        val missing = StremioEpisodeRules.StreamRank(null, 2160)
        val known = StremioEpisodeRules.StreamRank(78, 2160)
        val lower = StremioEpisodeRules.StreamRank(900, 1080)
        val comparison = StremioEpisodeRules.compareStreams(listOf(missing, lower, known))
        assertEquals(StremioEpisodeRules.StreamComparison(2160, 2, 1, 78, 1, 2), comparison)
        assertNull(StremioEpisodeRules.compareStreams(listOf(missing, lower, missing)).winner)
        assertNull(StremioEpisodeRules.compareStreams(listOf(missing, known, known)).winner)
    }

    @Test fun composeCardCombinesProviderQualityAndEmojiMetadata() {
        val labels = listOf("Fixture 4k", "Fixture.Episode.2160P.BluRay\nFixture Episode.mkv\n👤 78 💾 9.53 GB ⚙️ Fixture")
        assertEquals(StremioEpisodeRules.StreamRank(78,2160), StremioEpisodeRules.streamRank(labels))
        assertNull(StremioEpisodeRules.streamRank(listOf("Watch together", "👥 Watch with your friends")))
    }

    @Test fun numberedEpisodeRowAndDedicatedStreamHeadingHaveDistinctIdentities() {
        val titles=mapOf("pilot" to first.number, "second" to second.number)
        assertEquals(setOf(first.number),StremioEpisodeControls.identity(listOf("1. Pilot"),titles))
        assertEquals(setOf(second.number),StremioEpisodeControls.identity(listOf("Episode 2: Second"),titles))
        assertTrue(StremioEpisodeControls.identity(listOf("2. Pilot"),titles).isEmpty())
        assertNull(StremioEpisodeControls.heading("1. Pilot",mapOf(first.number to "pilot")))
        assertEquals(first.number,StremioEpisodeControls.heading("S01E01 – Pilot",mapOf(first.number to "pilot")))
        assertNull(StremioEpisodeControls.heading("S02E01 – Pilot",mapOf(first.number to "pilot")))
    }

    @Test fun episodeActionCanBeOnTheRowOrANamedSibling() {
        val root=control()
        val row=control(0,clickable=true)
        val title=control(1,first.number,"1. Pilot")
        val watched=control(1,label="Mark as watched",clickable=true)
        val secondEpisode=control(0,second.number,"2. Second",clickable=true)
        assertEquals(setOf(1),StremioEpisodeControls.candidates(listOf(root,row,title,watched,secondEpisode),first.number))
        val play=control(1,label="Show streams",clickable=true)
        val grouped=row.copy(clickable=false)
        assertEquals(setOf(4),StremioEpisodeControls.candidates(listOf(root,grouped,title,watched,play,secondEpisode),first.number))
    }

    @Test fun episodeActionRejectsStatusControlsSharedContainersAndAmbiguity() {
        val root=control(clickable=true)
        val group=control(0,clickable=true)
        val title=control(1,first.number,"1. Pilot")
        val unrelated=control(1,second.number,"2. Second")
        val watched=control(1,first.number,"Mark as watched",clickable=true)
        assertTrue(StremioEpisodeControls.candidates(listOf(root,group,title,unrelated,watched),first.number).isEmpty())
        val named=control(1,label="Play",clickable=true)
        assertTrue(StremioEpisodeControls.candidates(listOf(root,group.copy(usable=false),title,named),first.number).isEmpty())
        val secondAction=named.copy(labels=listOf("Select episode"))
        assertEquals(setOf(3,4),StremioEpisodeControls.candidates(
            listOf(root,group.copy(clickable=false),title,named,secondAction),first.number))
    }

    @Test fun streamScanComparesOffscreenCardsAndReturnsToTheWinner() {
        val scan=StremioStreamScan()
        val top=listOf(stream("first",2160,20))
        val middle=listOf(stream("best",2160,52),stream("third",2160,39))
        val bottom=listOf(stream("hd",1080,740))
        assertEquals(Step.Forward,scan.next(top,page("top",forward=true)))
        assertEquals(Step.Wait,scan.next(top,page("top",forward=true)))
        assertEquals(Step.Forward,scan.next(middle,page("middle",forward=true,backward=true)))
        assertEquals(Step.Backward,scan.next(bottom,page("bottom",backward=true)))
        assertTrue(scan.complete)
        assertEquals(Step.Play("best"),scan.next(middle,page("middle",forward=true,backward=true)))
    }

    @Test fun confirmedHeadingCanScrollBeforeAnyRankableCardAndPastEmptyPages() {
        val scan=StremioStreamScan()
        val top=page("episode heading and provider filters",forward=true)
        val middle=page("non-rankable provider action",forward=true,backward=true)
        val bottom=page("rankable cards",backward=true)
        assertEquals(Step.Forward,scan.next(emptyList(),top))
        assertEquals(Step.Wait,scan.next(emptyList(),top))
        assertEquals(Step.Forward,scan.next(emptyList(),middle))
        assertEquals(Step.Play("4k"),scan.next(listOf(stream("hd",1080,740),stream("4k",2160,8)),bottom))
        assertEquals(2,scan.pageChanges)
    }

    @Test fun scanRewindsAndDeclinesAChangedWinnerOnReturn() {
        val scan=StremioStreamScan()
        assertEquals(Step.Backward,scan.next(emptyList(),page("middle",forward=true,backward=true)))
        assertEquals(Step.Forward,scan.next(listOf(stream("best",2160,20)),page("top",forward=true)))
        assertEquals(Step.Backward,scan.next(listOf(stream("hd",1080,740)),page("bottom",backward=true)))
        assertEquals(Step.Unresolved,scan.next(listOf(stream("best",2160,19)),page("top",forward=true)))
        assertEquals(StremioStreamScan.Issue.CHANGED_WINNER,scan.issue)
    }

    @Test fun streamScanDoesNotPickBetweenTiedTopCards() {
        val scan=StremioStreamScan()
        assertEquals(Step.Forward,scan.next(listOf(stream("one",2160,50)),page("one",forward=true)))
        assertEquals(Step.Unresolved,scan.next(listOf(stream("two",2160,50)),page("two",backward=true)))
    }

    @Test fun duplicateLowerRankedCardsDoNotBlockAUniqueWinnerAcrossPages() {
        val scan=StremioStreamScan()
        val lower=stream("repeated",1080,900)
        val winner=stream("high quality",2160,12)
        assertEquals(Step.Forward,scan.next(listOf(lower,lower),page("duplicate group",forward=true)))
        assertEquals(Step.Play("high quality"),scan.next(listOf(winner,lower),page("last",backward=true)))
        assertNull(scan.issue)
    }

    @Test fun duplicateTopCardsRemainAmbiguousEvenWhenOnlyOneIsVisibleAtTheEnd() {
        val scan=StremioStreamScan()
        val winner=stream("repeated",2160,12)
        assertEquals(Step.Forward,scan.next(listOf(winner,winner),page("duplicate group",forward=true)))
        assertEquals(Step.Unresolved,scan.next(listOf(winner),page("last",backward=true)))
        assertEquals(StremioStreamScan.Issue.DUPLICATE_WINNER,scan.issue)
    }

    @Test fun changingRankForTheSameWouldBeWinnerMustBeRecheckedInANewScan() {
        val scan=StremioStreamScan()
        assertEquals(Step.Forward,scan.next(listOf(stream("same",2160,40)),page("one",forward=true)))
        assertEquals(Step.Unresolved,scan.next(listOf(stream("same",2160,45)),page("last",backward=true)))
        assertEquals(StremioStreamScan.Issue.CHANGED_WINNER,scan.issue)
    }

    @Test fun newLowerRankedCardsOnReturnDoNotInvalidateTheVerifiedLeader() {
        val scan=StremioStreamScan()
        val winner=stream("best",2160,78)
        assertEquals(Step.Forward,scan.next(listOf(winner),page("top",forward=true)))
        assertEquals(Step.Backward,scan.next(listOf(stream("old lower",1080,740)),page("last",backward=true)))
        assertEquals(Step.Play("best"),scan.next(listOf(winner,stream("new lower",2160,42)),page("top",forward=true)))
        assertEquals(1,scan.lowerRankChanges)
    }

    @Test fun returningToTheWinnerStopsForANewTiedOrStrongerCard() {
        val winner=stream("best",2160,78)
        for (new in listOf(stream("tie",2160,78),stream("more seeds",2160,79),stream("ultra",4320,2))) {
            val scan=StremioStreamScan()
            assertEquals(Step.Forward,scan.next(listOf(winner),page("top",forward=true)))
            assertEquals(Step.Backward,scan.next(listOf(stream("lower",1080,740)),page("last",backward=true)))
            assertEquals(Step.Unresolved,scan.next(listOf(winner,new),page("top",forward=true)))
            assertEquals(StremioStreamScan.Issue.NEW_CONTENDER,scan.issue)
        }
    }

    private fun page(label:String,forward:Boolean=false,backward:Boolean=false) =
        StremioStreamScan.Viewport(listOf(label),forward,backward)

    private fun control(parent:Int?=null, episode:EpisodeNumber?=null, label:String="", clickable:Boolean=false) =
        StremioEpisodeControls.Control(parent,setOfNotNull(episode),listOfNotNull(label.takeIf{it.isNotBlank()}),"",true,clickable)

    private fun stream(key:String, resolution:Int, seeds:Int) =
        StremioStreamScan.Card(key,StremioEpisodeRules.StreamRank(seeds,resolution))

    @Test fun catalogueExcludesSpecialsFutureEpisodesAndForeignIds() {
        val meta=JSONObject("""{
            "id":"tt0903747","type":"series","name":"Breaking Bad",
            "videos":[
                {"id":"tt0903747:2:1","season":2,"episode":1,"name":"Seven Thirty-Seven"},
                {"id":"tt0903747:1:1","season":1,"episode":1,"name":"Pilot"},
                {"id":"tt0903747:0:1","season":0,"episode":1,"name":"Special"},
                {"id":"tt0903747:2:2","season":2,"episode":2,"name":"Future","released":"2099-01-01T00:00:00Z"},
                {"id":"tt0012345:1:2","season":1,"episode":2,"name":"Unrelated"}
            ]
        }""")
        val series=StremioCatalog.parse("tt0903747",meta,Instant.parse("2026-12-04T00:00:00Z"))!!
        assertEquals(listOf(first.number,nextSeason.number),series.episodes.map{it.number})
        assertEquals("Pilot",series.episodes.first().title)
    }
}
