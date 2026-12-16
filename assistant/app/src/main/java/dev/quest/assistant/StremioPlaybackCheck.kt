package dev.quest.assistant

import org.json.JSONObject
import java.util.UUID

/** Fixed fields used to diagnose one local attempt. No transcripts, screen text or stream URLs. */
internal class StremioPlaybackCheck(
    val packageName: String,
    val stremioVersion: String?,
    private val selection: EpisodeSelection? = null,
    private val spokenRequest: Boolean = false,
    private val spokenApproval: Boolean = false
) {
    private val attempt = UUID.randomUUID().toString()
    var movie=selection is EpisodeSelection.Movie
    var movieConfirmed=false
    var modelTool=false
    var episode: EpisodeNumber? = null
    var stopAt = "catalogue"
    var catalogue = "pending"
    var link = "not-dispatched"
    var background = "not-started"
    var directDispatched = false
    var activeWindow = false
    var seriesVisible = false
    var matchingEpisode = false
    var numberedEpisode = false
    var selectedEpisode = false
    var episodeConfirmed = false
    var watchEpisodeRows = 0
    var watchStates = 0
    var watchScrolls = 0
    var streamHeading = false
    var candidates = 0
    var candidateWithSeeds = false
    var candidateWithQuality = false
    var streamScan = "not-started"
    var streamSelectionIssue: String? = null
    var streamComparison: StremioEpisodeRules.StreamComparison? = null
    var streamContainerSeen = false
    var streamScrolls = 0
    var streamScrollsAccepted = 0
    var streamForwardAccepted = 0
    var streamBackwardAccepted = 0
    var streamPageChanges = 0
    var lowerRankChangesOnReturn = 0
    var uniqueRankedStream = false
    var episodeCandidates = 0
    var episodeClickAttempted = false
    var episodeClickAccepted = false
    var streamClickAttempted = false
    var streamClickAccepted = false
    var selectedRank: StremioEpisodeRules.StreamRank? = null
    var playerSamples = 0
    var playerMaxNodes = 0
    var playerHiddenSamples = 0
    var revealAttempts = 0
    var revealAccepted = false
    var playerClock = false
    var clockAdvanced = false
    var playerControls = false
    var playbackObserved = false

    fun json(finished: Boolean = true): JSONObject = JSONObject()
        .put("schema_version", 3)
        .put("attempt", attempt)
        .put("finished", finished)
        .put("model_episode_tool",modelTool&&!movie)
        .put("model_movie_tool",modelTool&&movie)
        .put("movie_confirmed",movieConfirmed)
        .put("spoken_request", spokenRequest)
        .put("spoken_approval", spokenApproval)
        .put("request_kind", if(movie)"movie" else when (selection) {
            is EpisodeSelection.Exact -> "exact"
            EpisodeSelection.EarliestUnwatched -> "earliest-unwatched"
            EpisodeSelection.Next -> "next"
            else -> "unknown"
        })
        .put("episode_season", episode?.season)
        .put("episode_number", episode?.episode)
        .put("stremio_package", packageName)
        .put("stremio_version", stremioVersion)
        .put("last_stage", stopAt)
        .put("catalogue", catalogue)
        .put("link", link)
        .put("background_lookup", background)
        .put("direct_dispatched", directDispatched)
        .put("active_window_seen", activeWindow)
        .put("series_visible", seriesVisible)
        .put("matching_episode_seen", matchingEpisode)
        .put("numbered_episode_seen", numberedEpisode)
        .put("selected_episode_seen", selectedEpisode)
        .put("episode_confirmed", episodeConfirmed)
        .put("maximum_watch_episode_rows_seen", watchEpisodeRows)
        .put("maximum_explicit_watch_states_seen", watchStates)
        .put("watch_scrolls_attempted", watchScrolls)
        .put("stream_heading_seen", streamHeading)
        .put("maximum_rankable_streams_seen", candidates)
        .put("seed_counts_seen", candidateWithSeeds)
        .put("quality_seen", candidateWithQuality)
        .put("stream_scan", streamScan)
        .put("stream_selection_issue", streamSelectionIssue)
        .put("highest_reported_resolution", streamComparison?.resolution)
        .put("candidates_at_highest_resolution", streamComparison?.atResolution)
        .put("missing_seed_counts_at_highest_resolution", streamComparison?.withoutSeedCount)
        .put("highest_reported_seed_count", streamComparison?.greatestReportedSeeds)
        .put("ties_at_highest_reported_seed_count", streamComparison?.tiedReportedSeeds)
        .put("stream_container_seen", streamContainerSeen)
        .put("stream_scrolls_attempted", streamScrolls)
        .put("stream_scrolls_accepted", streamScrollsAccepted)
        .put("stream_forward_accepted", streamForwardAccepted)
        .put("stream_backward_accepted", streamBackwardAccepted)
        .put("stream_page_changes", streamPageChanges)
        .put("lower_rank_changes_on_return", lowerRankChangesOnReturn)
        .put("unique_ranked_stream_seen", uniqueRankedStream)
        .put("maximum_episode_action_candidates_seen", episodeCandidates)
        .put("episode_click_attempted", episodeClickAttempted)
        .put("episode_click_accepted", episodeClickAccepted)
        .put("stream_click_attempted", streamClickAttempted)
        .put("stream_click_accepted", streamClickAccepted)
        .put("selected_resolution", selectedRank?.resolution)
        .put("selected_seed_count", selectedRank?.seeds)
        .put("player_samples", playerSamples)
        .put("player_max_nodes", playerMaxNodes)
        .put("player_hidden_samples", playerHiddenSamples)
        .put("player_reveals", revealAttempts)
        .put("player_reveal_accepted", revealAccepted)
        .put("player_clock_seen", playerClock)
        .put("player_clock_advanced", clockAdvanced)
        .put("player_controls_seen", playerControls)
        .put("playback_observed", playbackObserved)
}
