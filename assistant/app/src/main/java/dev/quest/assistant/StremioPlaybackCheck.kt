package dev.quest.assistant

import org.json.JSONObject

/** Fixed fields used to diagnose one local attempt. No transcripts, screen text or stream URLs. */
internal class StremioPlaybackCheck(val packageName: String, val stremioVersion: String?) {
    var stopAt = "catalogue"
    var catalogue = "pending"
    var link = "not-dispatched"
    var activeWindow = false
    var seriesVisible = false
    var matchingEpisode = false
    var numberedEpisode = false
    var selectedEpisode = false
    var episodeConfirmed = false
    var streamHeading = false
    var candidates = 0
    var candidateWithSeeds = false
    var candidateWithQuality = false
    var streamScan = "not-started"
    var streamScrolls = 0
    var uniqueRankedStream = false
    var episodeCandidates = 0
    var episodeClickAttempted = false
    var episodeClickAccepted = false
    var streamClickAccepted = false
    var playerControls = false
    var playbackObserved = false

    fun json(): JSONObject = JSONObject()
        .put("schema_version", 2)
        .put("stremio_package", packageName)
        .put("stremio_version", stremioVersion)
        .put("last_stage", stopAt)
        .put("catalogue", catalogue)
        .put("link", link)
        .put("active_window_seen", activeWindow)
        .put("series_visible", seriesVisible)
        .put("matching_episode_seen", matchingEpisode)
        .put("numbered_episode_seen", numberedEpisode)
        .put("selected_episode_seen", selectedEpisode)
        .put("episode_confirmed", episodeConfirmed)
        .put("stream_heading_seen", streamHeading)
        .put("maximum_rankable_streams_seen", candidates)
        .put("seed_counts_seen", candidateWithSeeds)
        .put("quality_seen", candidateWithQuality)
        .put("stream_scan", streamScan)
        .put("stream_scrolls_attempted", streamScrolls)
        .put("unique_ranked_stream_seen", uniqueRankedStream)
        .put("maximum_episode_action_candidates_seen", episodeCandidates)
        .put("episode_click_attempted", episodeClickAttempted)
        .put("episode_click_accepted", episodeClickAccepted)
        .put("stream_click_accepted", streamClickAccepted)
        .put("player_controls_seen", playerControls)
        .put("playback_observed", playbackObserved)
}
