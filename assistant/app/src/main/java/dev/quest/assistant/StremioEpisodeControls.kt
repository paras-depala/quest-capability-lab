package dev.quest.assistant

internal object StremioEpisodeControls {
    data class Control(
        val parent: Int?,
        val episodes: Set<EpisodeNumber>,
        val labels: List<String>,
        val resourceId: String,
        val usable: Boolean,
        val clickable: Boolean
    )

    private val numberedTitle = Regex("""^(?:episode )?(\d{1,4}) (.+)$""")
    private val episodeHeading = Regex("""^s(\d{1,3}) ?e(\d{1,4}) (.+)$""")
    private val playbackActions = setOf("play", "play episode", "select episode", "watch episode", "show streams")
    private val secondaryAction = Regex(
        """\b(?:mark (?:as )?(?:not )?(?:un)?watched|watch status|(?:add to|remove from) (?:my )?library|trailer|more (?:options|actions)|(?:overflow|context) menu)\b"""
    )
    private val secondaryId = Regex("""\b(?:watch status|mark (?:as )?(?:un)?watched|library|trailer|overflow|menu)\b""")
    private val camelCase = Regex("""([a-z])([A-Z])""")

    fun identity(labels: List<String>, uniqueTitles: Map<String, EpisodeNumber>): Set<EpisodeNumber> = buildSet {
        labels.forEach { label ->
            StremioEpisodeRules.episodeNumber(label)?.let(::add)
            label.lineSequence().forEach { line ->
                val normalized = MediaRules.normalized(line)
                uniqueTitles[normalized]?.let(::add)
                numberedTitle.matchEntire(normalized)?.let { match ->
                    val (ordinal, title) = match.destructured
                    uniqueTitles[title]?.takeIf { it.episode == ordinal.toInt() }?.let(::add)
                }
            }
        }
    }

    fun heading(label: String, titles: Map<EpisodeNumber, String>): EpisodeNumber? {
        val match = episodeHeading.matchEntire(MediaRules.normalized(label)) ?: return null
        val (season, episode, title) = match.destructured
        return EpisodeNumber(season.toInt(), episode.toInt()).takeIf { titles[it] == title }
    }

    private fun mainAction(node: Control): Boolean =
        node.usable && node.labels.none { label ->
            StremioEpisodeRules.watchStatus(listOf(label)) != null ||
                secondaryAction.containsMatchIn(MediaRules.normalized(label))
        } && !secondaryId.containsMatchIn(MediaRules.normalized(camelCase.replace(node.resourceId, "$1 $2")))

    fun candidates(nodes: List<Control>, episode: EpisodeNumber): Set<Int> {
        val requested = setOf(episode)
        val matches = nodes.indices.filter { nodes[it].episodes == requested && mainAction(nodes[it]) }
        if (matches.isEmpty()) return emptySet()
        val children = nodes.indices.groupBy { nodes[it].parent }
        val rows = matches.map { start ->
            generateSequence(start) { nodes[it].parent }.take(4)
                .takeWhile { nodes[it].parent != null && mainAction(nodes[it]) }
                .map { index -> index to smallBranch(index, children) }
                .takeWhile { (_, branch) -> branch?.flatMap { nodes[it].episodes }?.toSet() == requested }
                .map { (index, branch) -> index to requireNotNull(branch) }
                .toList()
        }
        val episodeClicks = rows.mapNotNull { row ->
            row.firstOrNull { (index, _) ->
                val node = nodes[index]
                node.clickable && (node.episodes == requested || node.labels.isEmpty() ||
                    node.labels.any { MediaRules.normalized(it) in playbackActions })
            }?.first
        }.toSet()
        if (episodeClicks.isNotEmpty()) return episodeClicks

        // Use a named playback button inside the nearest branch tied to one episode.
        return rows.flatMap { row ->
            row.firstNotNullOfOrNull { (_, branch) ->
                branch.filter { index ->
                    val node = nodes[index]
                    node.clickable && mainAction(node) &&
                        node.labels.any { MediaRules.normalized(it) in playbackActions }
                }.takeIf { it.isNotEmpty() }
            }.orEmpty()
        }.toSet()
    }
}

internal fun smallBranch(index: Int, children: Map<Int?, List<Int>>): List<Int>? {
    val branch = mutableListOf(index)
    var i = 0
    while (i < branch.size) {
        branch.addAll(children[branch[i++]].orEmpty())
        if (branch.size > 18) return null
    }
    return branch
}
