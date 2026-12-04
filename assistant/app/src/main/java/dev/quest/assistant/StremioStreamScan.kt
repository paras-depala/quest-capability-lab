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
        DUPLICATE_WINNER, CHANGED_WINNER, LIST_CHANGED, WINNER_MISSING
    }
    private data class Seen(val ranks: MutableSet<StremioEpisodeRules.StreamRank>, var visibleCopies: Int)

    private val seen = linkedMapOf<String, Seen>()
    private var beforeScroll: Viewport? = null
    private var bestKey: String? = null
    private var reachedStart = false
    var pageChanges = 0
        private set
    var complete = false
        private set
    var issue: Issue? = null
        private set
    var comparison: StremioEpisodeRules.StreamComparison? = null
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
            val winner = candidates[best].key
            val entry = seen.getValue(winner)
            if (entry.visibleCopies > 1) return unresolved(Issue.DUPLICATE_WINNER)
            if (entry.ranks.size != 1) return unresolved(Issue.CHANGED_WINNER)
            bestKey = winner
        } else if (cards.any { seen[it.key]?.ranks?.contains(it.rank) != true }) {
            return unresolved(Issue.LIST_CHANGED)
        }
        val best = bestKey ?: return unresolved(Issue.WINNER_MISSING)
        val winners = cards.count { it.key == best }
        if (winners > 1) return unresolved(Issue.DUPLICATE_WINNER)
        if (winners == 1) return Step.Play(best)
        return if (viewport.backward) scroll(viewport, Step.Backward) else unresolved(Issue.WINNER_MISSING)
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
