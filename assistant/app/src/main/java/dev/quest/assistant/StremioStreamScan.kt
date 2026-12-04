package dev.quest.assistant

/** A page-by-page comparison. The service always resolves UI controls from the current page. */
internal class StremioStreamScan {
    data class Card(val key: String, val rank: StremioEpisodeRules.StreamRank)
    data class Viewport(val rows: List<String>, val forward: Boolean, val backward: Boolean)
    sealed interface Step {
        data object Wait : Step
        data object Forward : Step
        data object Backward : Step
        data class Play(val key: String) : Step
        data object Unresolved : Step
    }

    enum class Issue {
        RESOLUTION_UNAVAILABLE, SEED_COUNTS_UNAVAILABLE, SEED_COUNT_TIE,
        DUPLICATE_WINNER, CHANGED_WINNER, NEW_CONTENDER, WINNER_MISSING
    }
    private data class Seen(val ranks: MutableSet<StremioEpisodeRules.StreamRank>, var visibleCopies: Int)

    private val seen = linkedMapOf<String, Seen>()
    private var beforeScroll: Viewport? = null
    private var winner: Card? = null
    private var reachedStart = false
    var pageChanges = 0
        private set
    var complete = false
        private set
    var issue: Issue? = null
        private set
    var comparison: StremioEpisodeRules.StreamComparison? = null
        private set
    var lowerRankChanges = 0
        private set

    fun next(cards: List<Card>, viewport: Viewport): Step {
        beforeScroll?.let { previous ->
            if (viewport == previous) return Step.Wait
            beforeScroll = null
            pageChanges++
        }
        if (!reachedStart) {
            if (viewport.backward) return scroll(viewport, Step.Backward)
            reachedStart = true
        }
        if (!complete) {
            cards.groupBy(Card::key).forEach { (key, visible) ->
                val entry = seen.getOrPut(key) { Seen(mutableSetOf(), 0) }
                entry.ranks.addAll(visible.map(Card::rank))
                entry.visibleCopies = maxOf(entry.visibleCopies, visible.size)
            }
            if (viewport.forward) return scroll(viewport, Step.Forward)
            complete = true
            val candidates = seen.flatMap { (key, entry) -> entry.ranks.map { Card(key, it) } }
            val ranking = StremioEpisodeRules.compareStreams(candidates.map(Card::rank))
            comparison = ranking
            val best = ranking.winner ?: return unresolved(when {
                ranking.resolution == null -> Issue.RESOLUTION_UNAVAILABLE
                ranking.greatestReportedSeeds == null -> Issue.SEED_COUNTS_UNAVAILABLE
                else -> Issue.SEED_COUNT_TIE
            })
            val selected = candidates[best]
            val entry = seen.getValue(selected.key)
            if (entry.visibleCopies > 1) return unresolved(Issue.DUPLICATE_WINNER)
            if (entry.ranks.size != 1) return unresolved(Issue.CHANGED_WINNER)
            winner = selected
        } else {
            val selected = winner ?: return unresolved(Issue.WINNER_MISSING)
            val changes = cards.filter { seen[it.key]?.ranks?.contains(it.rank) != true }
            if (changes.any { it.key == selected.key }) return unresolved(Issue.CHANGED_WINNER)
            if (changes.any { couldDisplace(it.rank, selected.rank) }) return unresolved(Issue.NEW_CONTENDER)
            lowerRankChanges += changes.size
            for (card in changes) {
                val entry = seen.getOrPut(card.key) { Seen(mutableSetOf(), 0) }
                entry.ranks.add(card.rank)
            }
        }
        val best = winner?.key ?: return unresolved(Issue.WINNER_MISSING)
        val winners = cards.count { it.key == best }
        if (winners > 1) return unresolved(Issue.DUPLICATE_WINNER)
        if (winners == 1) return Step.Play(best)
        return if (viewport.backward) scroll(viewport, Step.Backward) else unresolved(Issue.WINNER_MISSING)
    }

    private fun couldDisplace(rank: StremioEpisodeRules.StreamRank, selected: StremioEpisodeRules.StreamRank): Boolean {
        val resolution = rank.resolution ?: return false
        val top = requireNotNull(selected.resolution)
        if (resolution != top) return resolution > top
        return (rank.seeds ?: -1) >= (selected.seeds ?: -1)
    }

    private fun unresolved(reason: Issue): Step {
        issue = reason
        return Step.Unresolved
    }

    private fun scroll(viewport: Viewport, step: Step): Step {
        beforeScroll = viewport
        return step
    }
}
