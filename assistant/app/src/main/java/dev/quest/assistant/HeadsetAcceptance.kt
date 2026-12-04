package dev.quest.assistant

import android.os.SystemClock

/** Process-local diagnostics. Retains only fixed evidence labels and scoped search outcomes. */
internal object HeadsetAcceptance {
    const val TITLE = "Acceptance checks"

    enum class Signal(val label: String) {
        PANEL_MIC("Foreground microphone reported ready"),
        APPROVAL_ARMED("Spoken approval armed"),
        APPROVAL_DENIED("Spoken denial received by pending approval"),
        APPROVAL_GRANTED("Spoken approval received by pending approval"),
        BACKGROUND_MIC("Background microphone reported ready"),
        WAKE("Background wake phrase recognized"),
        STATUS("Background status command recognized"),
        SLEEP("Background sleep command recognized"),
        MIC_OFF("Background recorder stopped on spoken request"),
        STOP("Stop command recognized in background"),
        MEDIA_STOPPED("Active media operation stopped"),
        YOUTUBE_PROMPT_CLOSED("YouTube sign-in invitation disappeared after its Close action"),
        PLAYBACK_PLAYER("Matching result selected and the player exposed Pause"),
        PAUSED("Same player window exposed Play or Resume after Pause"),
        RESUMED("Same player window exposed Pause after Resume"),
        VISION_FRAME("Local screen capture returned a valid frame"),
        VISION_PREVIEW("Local Vision preview opened"),
        VISION_DISCARDED("Local Vision frame discarded"),
        VISION_DENIED("Android screen-sharing result was cancelled")
    }

    private data class Check(val label: String, val signals: Set<Signal>)
    private val checks = listOf(
        Check("Foreground microphone", setOf(Signal.PANEL_MIC)),
        Check("Spoken approval", setOf(Signal.APPROVAL_ARMED, Signal.APPROVAL_DENIED, Signal.APPROVAL_GRANTED)),
        Check("Background wake, status and sleep", setOf(Signal.BACKGROUND_MIC, Signal.WAKE, Signal.STATUS, Signal.SLEEP)),
        Check("Background microphone stop", setOf(Signal.MIC_OFF)),
        Check("Background Stop command", setOf(Signal.STOP)),
        Check("Media operation cancellation", setOf(Signal.MEDIA_STOPPED)),
        Check("YouTube optional prompt dismissal", setOf(Signal.YOUTUBE_PROMPT_CLOSED)),
        Check("Playback started according to player controls", setOf(Signal.PLAYBACK_PLAYER)),
        Check("Pause and Resume according to player controls", setOf(Signal.PAUSED, Signal.RESUMED)),
        Check("Vision capture and cancellation", setOf(Signal.VISION_FRAME, Signal.VISION_PREVIEW, Signal.VISION_DISCARDED, Signal.VISION_DENIED))
    )

    val media = AcceptanceMediaChecks()
    private var setup: List<String> = emptyList()
    private val observed = mutableSetOf<Signal>()
    var persist: (String) -> Unit = {}
    val started get() = setup.isNotEmpty()
    private var displayDeadline = 0L

    fun begin(microphone: Boolean, backgroundVoice: Boolean, mediaAccessibility: MediaAccessState) {
        setup = listOf(
            "Microphone permission · " + if (microphone) "Granted" else "Unavailable",
            "Background voice session · " + if (backgroundVoice) "Enabled" else "Off",
            "Media accessibility service · " + mediaAccessibility.label
        )
        observed.clear()
        displayDeadline = 0L
        save()
    }

    fun requestResultsDisplay() { displayDeadline = SystemClock.elapsedRealtime() + 10_000L }

    fun consumeResultsDisplay(): Boolean {
        val requested = SystemClock.elapsedRealtime() < displayDeadline
        displayDeadline = 0L
        return requested
    }

    fun note(signal: Signal) {
        if (started && observed.add(signal)) save()
    }

    fun save() { if (started) persist(report()) }
    fun cancel(detail: String) {
        media.cancel(detail)
        save()
    }

    fun noteMedia(request: MediaRequest, evidence: MediaEvidence) {
        if (request.play && evidence == MediaEvidence.PLAYER_CONTROL) note(Signal.PLAYBACK_PLAYER)
        if (evidence == MediaEvidence.STOPPED) note(Signal.MEDIA_STOPPED)
    }

    fun report() = buildString {
        appendLine("Device setup at the start of the run")
        appendLine(setup.joinToString("\n").ifEmpty { "Ready to run." })
        appendLine()
        appendLine("Native media checks")
        appendLine(media.summary())
        appendLine()
        appendLine("Device events")
        appendLine("These reflect actions observed after the run started. The automatic media sweep does not perform spoken approval, background voice or Vision tests.")
        for (check in checks) {
            val seen = check.signals.intersect(observed)
            val status = when (seen.size) {
                0 -> "Unverified"
                check.signals.size -> "Observed"
                else -> "Partially observed"
            }
            appendLine(check.label + " · " + status)
            seen.forEach { appendLine("  " + it.label) }
        }
        appendLine()
        appendLine("Audible output, the system microphone indicator, capture contents and immersive avatar visibility require external evidence.")
    }
}
