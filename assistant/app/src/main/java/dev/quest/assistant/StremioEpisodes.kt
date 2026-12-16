package dev.quest.assistant

internal data class EpisodeNumber(val season: Int, val episode: Int) : Comparable<EpisodeNumber> {
    override fun compareTo(other: EpisodeNumber): Int =
        compareValuesBy(this, other, EpisodeNumber::season, EpisodeNumber::episode)
    val label get() = "season $season episode $episode"
}

internal sealed interface EpisodeSelection {
    data class Exact(val number: EpisodeNumber) : EpisodeSelection
    data class Movie(val year:Int?=null,val expectedId:String?=null) : EpisodeSelection
    data object EarliestUnwatched : EpisodeSelection
    data object Next : EpisodeSelection
    data object Incomplete : EpisodeSelection
}

internal data class StremioEpisode(val number: EpisodeNumber, val title: String)
internal data class StremioSeries(val id: String, val title: String, val episodes: List<StremioEpisode>, val movieYear:Int?=null) {
    fun startingSeason(episode:StremioEpisode?):Int? =
        episode?.number?.season ?: episodes.firstOrNull()?.number?.season
}
internal data class StremioEpisodeCursor(val seriesId: String, val seriesTitle: String, val episode: EpisodeNumber)

internal object StremioEpisodeRules {
    enum class WatchStatus { WATCHED, UNWATCHED }

    private val idFormat = Regex("tt[0-9]{6,12}")
    private val words = listOf(
        "zero", "one", "two", "three", "four", "five", "six", "seven", "eight", "nine", "ten",
        "eleven", "twelve", "thirteen", "fourteen", "fifteen", "sixteen", "seventeen", "eighteen",
        "nineteen", "twenty"
    )
    private val spelled = Regex(
        """^(.+?)\s+season\s+(\w+)\s*[,;.]?\s+episode\s+(\w+)(?:\s*\([^()\r\n]{1,80}\))?$""",
        RegexOption.IGNORE_CASE
    )
    private val compact = Regex("""^(.+?)\s+S(\d{1,3})\s*E(\d{1,4})$""", RegexOption.IGNORE_CASE)
    private val episodeWords = Regex("""\b(?:season|episode)\s+(?:\d+|${words.joinToString("|")})\b""", RegexOption.IGNORE_CASE)
    private val ordinalTag = Regex("""(?:^|\b)(?:s(\d{1,3})\s*e(\d{1,4})|season\s+(\d{1,3})\s+episode\s+(\d{1,4}))(?:\b|$)""")

    fun parseTitle(raw: String): Pair<String, EpisodeSelection> {
        val match = spelled.matchEntire(raw) ?: compact.matchEntire(raw)
        if (match != null) {
            val (_, title, season, episode) = match.groupValues
            val s = number(season)
            val e = number(episode)
            return title.trim().trimEnd(',', ';', '.').trimEnd() to if (s != null && e != null) EpisodeSelection.Exact(EpisodeNumber(s, e))
                else EpisodeSelection.Incomplete
        }
        return raw to if (episodeWords.containsMatchIn(raw)) EpisodeSelection.Incomplete else EpisodeSelection.EarliestUnwatched
    }

    internal fun number(raw: String): Int? =
        (raw.toIntOrNull() ?: words.indexOf(raw.lowercase(java.util.Locale.ROOT))).takeIf { it in 1..9999 }

    fun nextCommand(text: String): Boolean = MediaRules.normalized(text) in setOf(
        "play the next episode", "play next episode", "next episode",
        "play the next episode on stremio", "play next episode on stremio", "next episode on stremio"
    )

    fun validId(id: String) = idFormat.matches(id)

    fun detailUri(seriesId: String, number: EpisodeNumber? = null): String? {
        if (!validId(seriesId) || number != null && (number.season !in 1..9999 || number.episode !in 1..9999)) return null
        val episode = number?.let { "/$seriesId:${it.season}:${it.episode}" }.orEmpty()
        return "stremio:///detail/series/$seriesId$episode"
    }

    fun exact(episodes: List<StremioEpisode>, number: EpisodeNumber) =
        episodes.singleOrNull { it.number == number }

    fun next(episodes: List<StremioEpisode>, previous: EpisodeNumber): StremioEpisode? =
        episodes.filter { it.number > previous }.minByOrNull { it.number }

    fun firstNotKnownWatched(episodes: List<StremioEpisode>, status: Map<EpisodeNumber, WatchStatus>) =
        episodes.filter { status[it.number] != WatchStatus.WATCHED }.minByOrNull { it.number }

    fun episodeNumber(label: String): EpisodeNumber? {
        val parts = ordinalTag.findAll(MediaRules.normalized(label)).map { it.groupValues }.toList().singleOrNull()
            ?: return null
        val season = (parts[1].ifEmpty { parts[3] }).toInt()
        val episode = (parts[2].ifEmpty { parts[4] }).toInt()
        return EpisodeNumber(season, episode).takeIf { season > 0 && episode > 0 }
    }

    fun watchStatus(labels: List<String>): WatchStatus? = labels.flatMap { it.lineSequence().toList() }
        .mapNotNull { label ->
            when (MediaRules.normalized(label)) {
                "watched", "mark as unwatched", "mark as not watched" -> WatchStatus.WATCHED
                "unwatched", "not watched", "mark as watched", "in progress" -> WatchStatus.UNWATCHED
                else -> null
            }
        }.distinct().singleOrNull()

    data class StreamRank(val seeds: Int?, val resolution: Int?)
    data class StreamComparison(
        val resolution: Int?,
        val atResolution: Int,
        val withoutSeedCount: Int,
        val greatestReportedSeeds: Int?,
        val tiedReportedSeeds: Int,
        val winner: Int?
    )

    private const val SEED_COUNT = """(?:\d{1,3}(?:,\d{3}){1,2}|\d{1,7})"""
    private val seeds = Regex("""(?:\b($SEED_COUNT)\s*seed(?:er)?s?\b|\bseed(?:er)?s?\s*[:=]?\s*($SEED_COUNT)\b|[👤👥]\uFE0F?\s*($SEED_COUNT)\b)""", RegexOption.IGNORE_CASE)
    private val resolutions = Regex("""\b(4320p|8k|2160p|4k|uhd|1440p|1080p|720p|576p|480p|360p)\b""", RegexOption.IGNORE_CASE)

    fun streamRank(labels: List<String>): StreamRank? {
        val text = labels.joinToString("\n")
        if (MediaRules.unsafe(text)) return null
        val counts = seeds.findAll(text).map { match ->
            match.groupValues.drop(1).first { it.isNotEmpty() }.replace(",", "").toInt()
        }.distinct().toList()
        val sizes = resolutions.findAll(text).map { match ->
            when (match.value.lowercase(java.util.Locale.ROOT)) {
                "8k" -> 4320
                "4k", "uhd" -> 2160
                else -> match.value.dropLast(1).toInt()
            }
        }.distinct().toList()
        if (counts.size > 1 || sizes.size > 1 || counts.isEmpty() && sizes.isEmpty()) return null
        return StreamRank(counts.singleOrNull(), sizes.singleOrNull())
    }

    fun streamKey(labels: List<String>): String = seeds.replace(labels.joinToString("\n"), "seeders")

    fun compareStreams(ranks: List<StreamRank>): StreamComparison {
        val resolution = ranks.mapNotNull { it.resolution }.maxOrNull()
            ?: return StreamComparison(null, 0, 0, null, 0, null)
        val highest = ranks.indices.filter { ranks[it].resolution == resolution }
        val known = highest.mapNotNull { ranks[it].seeds }
        val mostSeeders = known.maxOrNull()
        val leaders = if (mostSeeders == null) emptyList() else highest.filter { ranks[it].seeds == mostSeeders }
        return StreamComparison(resolution, highest.size, highest.size - known.size, mostSeeders, leaders.size,
            highest.singleOrNull() ?: leaders.singleOrNull())
    }
}
