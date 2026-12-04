package dev.quest.assistant

/** A page-by-page comparison. The service always resolves UI controls from the current page. */
internal class StremioStreamScan {
    data class Card(val key: String, val rank: StremioEpisodeRules.StreamRank)
    sealed interface Step {
        data object Wait : Step
        data object Forward : Step
        data object Backward : Step
        data class Play(val key: String) : Step
        data object Unresolved : Step
    }

    private val seen = linkedMapOf<String, StremioEpisodeRules.StreamRank>()
    private var beforeScroll: List<Card>? = null
    private var bestKey: String? = null
    var complete = false
        private set

    fun next(cards: List<Card>, forward: Boolean, backward: Boolean): Step {
        if (cards.isEmpty() || cards == beforeScroll) return Step.Wait
        if (cards.map { it.key }.toSet().size != cards.size) return Step.Unresolved
        if (!complete) {
            cards.forEach { seen[it.key] = it.rank }
            if (forward) {
                beforeScroll = cards
                return Step.Forward
            }
            complete = true
            val best = StremioEpisodeRules.bestStream(seen.values.toList()) ?: return Step.Unresolved
            bestKey = seen.keys.elementAt(best)
        }
        val best = bestKey ?: return Step.Unresolved
        if (cards.any { it.key == best }) return Step.Play(best)
        if (!backward) return Step.Unresolved
        beforeScroll = cards
        return Step.Backward
    }
}
