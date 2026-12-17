package dev.quest.assistant

import kotlin.math.ceil
import kotlin.math.sqrt

/** One independent microphone trial. Only frame levels and counters survive add(). */
internal class VoiceLevelStats(private val alternate: Boolean) {
    private val levels = ArrayList<Int>(175)
    private var clipped = 0
    private var nonzeroFrames = 0
    val nonzero: Int get() = nonzeroFrames

    // Highest whole RMS floor cleared by three consecutive 20 ms frames.
    val sustained60: Int get() = (2 until levels.size).maxOfOrNull { i ->
        minOf(levels[i - 2], levels[i - 1], levels[i])
    } ?: 0

    // Changing the floor also changes when QuietSpeechCapture adapts its noise estimate.
    // Each simulation must therefore have its own noise and endpoint history.
    private inner class Gate(val floor: Int) {
        private val endpoint = QuietEndpoint(32, 5, adaptive = true)
        private var noise = 30.0
        var minGate = Int.MAX_VALUE
        var maxGate = 0
        var starts = 0
        var complete = 0

        fun accept(rms: Double) {
            val base = if (alternate) maxOf(35.0, noise * 2.3) else maxOf(50.0, noise * 2.7)
            val threshold = maxOf(floor.toDouble(), base.coerceAtMost(1800.0) * 1.25)
            // Report the smallest passing whole RMS, but compare at full precision.
            val whole = ceil(threshold).toInt()
            minGate = minOf(minGate, whole)
            maxGate = maxOf(maxGate, whole)
            val voiced = rms >= threshold
            if (!endpoint.active && !voiced) noise = (noise * .94 + rms * .06).coerceIn(10.0, 650.0)
            when (endpoint.accept(voiced)) {
                QuietEndpoint.Event.START -> starts++
                QuietEndpoint.Event.COMPLETE -> complete++
                else -> Unit
            }
        }
    }

    private val gates = listOf(50, 75, 100, 125, 150, 175, 200, 250, 300, 400, 500,
        650, 800, 1000, 1250, 1500, 2000, 2500, 3000).map { Gate(it) }
    private val current = gates.single { it.floor == 125 }

    fun add(frame: ShortArray) {
        require(frame.size == QuietEndpoint.FRAME_SAMPLES)
        var squares = 0.0
        for (sample in frame) {
            if (sample == Short.MIN_VALUE || sample == Short.MAX_VALUE) clipped++
            val x = sample.toDouble()
            squares += x * x
        }
        if (squares > 0.0) nonzeroFrames++
        val rms = sqrt(squares / frame.size)
        levels.add(rms.toInt())
        for (gate in gates) gate.accept(rms)
    }

    fun summary(): String = buildString {
        val sorted = levels.sorted()
        val p95 = if (sorted.isEmpty()) 0 else sorted[(95 * sorted.size - 1) / 100]
        append("peak20=${sorted.lastOrNull() ?: 0} sustained60=$sustained60 p95=$p95")
        append(" minGate=${if (sorted.isEmpty()) 0 else current.minGate} maxGate=${current.maxGate}")
        append(" starts=${current.starts} complete=${current.complete} nonzero=$nonzero clipped=$clipped")
        for (gate in gates) append(" f${gate.floor}=${gate.starts}")
    }
}
