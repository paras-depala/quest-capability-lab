package dev.quest.assistant

/** One bounded media sweep. A stale callback cannot update a later sweep. */
internal class AcceptanceMediaChecks {
    enum class Status(val label: String) {
        PENDING("Pending"), QUEUED("Queued"), RUNNING("Running"), OBSERVED("Observed"),
        UNVERIFIED("Unverified"), UNAVAILABLE("Unavailable"), CANCELLED("Cancelled")
    }

    enum class Check(
        val label: String,
        val request: MediaRequest? = null,
        val control: PlaybackControl? = null
    ) {
        YOUTUBE_SEARCH("YouTube search"),
        YOUTUBE_PLAY("YouTube playback", MediaRequest(MediaApp.YOUTUBE, "solar system", play = true, topic = true)),
        YOUTUBE_PAUSE("YouTube Pause", control = PlaybackControl.PAUSE),
        YOUTUBE_RESUME("YouTube Resume", control = PlaybackControl.RESUME),
        YOUTUBE_END_PAUSED("Leave YouTube paused", control = PlaybackControl.PAUSE),
        STREMIO_SEARCH("Stremio search", MediaRequest(MediaApp.STREMIO, "Breaking Bad", play = false, topic = false)),
        NETFLIX_SEARCH("Netflix search", MediaRequest(MediaApp.NETFLIX, "Stranger Things", play = false, topic = false))
    }

    data class Result(val status: Status, val detail: String = "")
    class Probe(val check: Check, val player: PlaybackTarget?)

    private val results = Check.entries.associateWith { Result(Status.PENDING) }.toMutableMap()
    private var permissionEpoch = 0L
    private var active: Probe? = null
    private var player: PlaybackTarget? = null

    fun start(epoch: Long): Boolean {
        if (running()) return false
        permissionEpoch = epoch
        player = null
        Check.entries.forEach { results[it] = Result(Status.QUEUED) }
        return true
    }

    fun running() = active != null || results.values.any { it.status == Status.QUEUED }

    fun next(epoch: Long): Probe? {
        if (epoch != permissionEpoch) {
            cancel("Session permissions changed.")
            return null
        }
        if (active != null) return null
        val check = Check.entries.firstOrNull { it != Check.YOUTUBE_SEARCH && results[it]?.status == Status.QUEUED }
            ?: return null
        results[check] = Result(Status.RUNNING)
        if (check == Check.YOUTUBE_PLAY) results[Check.YOUTUBE_SEARCH] = Result(Status.RUNNING)
        val canControl = check.control != null &&
            (check != Check.YOUTUBE_RESUME || results[Check.YOUTUBE_PAUSE]?.status == Status.OBSERVED)
        return Probe(check, player.takeIf { canControl }).also { active = it }
    }

    fun isCurrent(probe: Probe) = active === probe

    fun finish(probe: Probe, result: Result): Boolean = finish(probe, result, result)

    private fun finish(probe: Probe, result: Result, searchResult: Result): Boolean {
        if (!isCurrent(probe)) return false
        results[probe.check] = result
        if (probe.check == Check.YOUTUBE_PLAY) results[Check.YOUTUBE_SEARCH] = searchResult
        active = null
        return true
    }

    fun finish(probe: Probe, outcome: MediaOutcome): Boolean {
        if (!isCurrent(probe)) return false
        val expected = when (probe.check.control) {
            PlaybackControl.PAUSE -> MediaEvidence.PAUSED
            PlaybackControl.RESUME -> MediaEvidence.RESUMED
            null -> if (probe.check.request?.play == true) MediaEvidence.PLAYER_CONTROL else MediaEvidence.MATCHING_RESULTS
        }
        val status = when (outcome.evidence) {
            expected -> Status.OBSERVED
            MediaEvidence.STOPPED -> Status.CANCELLED
            else -> Status.UNVERIFIED
        }
        if (probe.check == Check.YOUTUBE_PLAY && status == Status.OBSERVED) {
            player = outcome.player?.takeIf { it.app == MediaApp.YOUTUBE && it.packageName in MediaApp.YOUTUBE.packages }
        }
        val search = when {
            outcome.searchObserved -> Result(Status.OBSERVED, "Matching video results were visible in YouTube.")
            status == Status.OBSERVED -> Result(Status.UNVERIFIED, "No matching search results were independently observed.")
            else -> Result(status, outcome.detail)
        }
        return finish(probe, Result(status, outcome.detail), search)
    }

    fun cancel(detail: String = "Stopped by you.") {
        active = null
        results.replaceAll { _, result ->
            if (result.status == Status.QUEUED || result.status == Status.RUNNING)
                Result(Status.CANCELLED, detail)
            else result
        }
    }

    fun unavailable(detail: String) {
        results.replaceAll { _, result ->
            if (result.status == Status.QUEUED) Result(Status.UNAVAILABLE, detail) else result
        }
    }

    fun summary() = Check.entries.joinToString("\n") { check ->
        val result = results.getValue(check)
        check.label + " · " + result.status.label +
            if (result.detail.isBlank()) "" else "\n  " + result.detail
    }
}
