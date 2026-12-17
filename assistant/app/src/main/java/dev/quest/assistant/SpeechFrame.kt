package dev.quest.assistant

/** A clip-relative cursor shared by diagnostics and future avatar animation.
 * No waveform, prompt or voice recording escapes the audio output worker. */
internal data class SpeechFrame(val positionMs: Long, val durationMs: Long, val level: Float, val sampleRate: Int) {
    companion object {
        fun at(samples: ShortArray, position: Int, rate: Int): SpeechFrame? {
            if (position !in samples.indices || rate <= 0) return null
            val end = minOf(samples.size, position + maxOf(1, rate / 50))
            var sum = 0.0
            for (i in position until end) sum += samples[i].toDouble() * samples[i]
            val rms = kotlin.math.sqrt(sum / (end - position)) / 32768.0
            return SpeechFrame(position * 1000L / rate, samples.size * 1000L / rate, rms.toFloat(), rate)
        }
    }
}
