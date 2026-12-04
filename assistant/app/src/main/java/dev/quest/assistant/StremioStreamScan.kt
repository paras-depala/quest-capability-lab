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

    private val seen = linkedMapOf<String, StremioEpisodeRules.StreamRank>()
    private var beforeScroll: Viewport? = null
    private var bestKey: String? = null
    private var reachedStart = false
    var pageChanges = 0
        private set
    var complete = false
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
        if (cards.map { it.key }.toSet().size != cards.size) return Step.Unresolved
        if (!complete) {
            cards.forEach { seen[it.key] = it.rank }
            if (viewport.forward) return scroll(viewport, Step.Forward)
            complete = true
            val best = StremioEpisodeRules.bestStream(seen.values.toList()) ?: return Step.Unresolved
            bestKey = seen.keys.elementAt(best)
        } else if (cards.any { seen[it.key] != it.rank }) {
            return Step.Unresolved
        }
        val best = bestKey ?: return Step.Unresolved
        if (cards.any { it.key == best }) return Step.Play(best)
        return if (viewport.backward) scroll(viewport, Step.Backward) else Step.Unresolved
    }

    private fun scroll(viewport: Viewport, step: Step): Step {
        beforeScroll = viewport
        return step
    }
}
