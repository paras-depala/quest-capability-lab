package dev.quest.assistant

import java.util.concurrent.atomic.AtomicBoolean

internal enum class MicrophoneIssue(val message: String) {
    PERMISSION("Microphone permission needed"),
    MUTED("Microphone muted · check headset settings"),
    SILENCED("Android paused microphone access"),
    UNAVAILABLE("Microphone unavailable · check access");

    companion object {
        fun retryable(message: String) = entries.any { it != PERMISSION && it.message == message }

        fun detect(granted: Boolean, muted: Boolean, silenced: Boolean) = when {
            !granted -> PERMISSION
            muted -> MUTED
            silenced -> SILENCED
            else -> null
        }
    }
}

/** One recorder and all its pending decodes share this lifetime. Once access
 * is lost only a new capture may deliver speech, even if the OS unmutes first. */
internal class MicrophoneGuard(
    private val currentIssue: () -> MicrophoneIssue?,
    private val failure: (String) -> Unit
) {
    val cancelled = AtomicBoolean()
    private val stopped = AtomicBoolean()

    fun stop() {
        stopped.set(true)
        cancelled.set(true)
    }

    fun fail(message: String) {
        if (cancelled.compareAndSet(false, true)) failure(message)
    }

    fun mayReportFailure() = !stopped.get()

    fun available(): Boolean {
        if (cancelled.get()) return false
        currentIssue()?.let { fail(it.message) }
        return !cancelled.get()
    }

    fun fresh(lastVoice: Long, now: Long) = !cancelled.get() && now - lastVoice in 0L..15_000L
}
