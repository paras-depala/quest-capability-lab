package dev.quest.assistant

/** A prompt has a bounded setup period. Repeats never extend a decision. */
internal class DecisionTiming(start:Long) {
    private val setupLimit = start + 45_000L
    private var deadline = setupLimit
    private var opened = false
    fun expired(now:Long) = now >= deadline
    fun remaining(now:Long) = (deadline-now).coerceAtLeast(0L)
    fun firstReady(now:Long) {
        if (!opened && !expired(now)) {
            deadline = now + 45_000L
            opened = true
        }
    }
}
