package dev.quest.assistant

/** In-memory checklist for one device run. Signals and user observations are separate. */
internal object HeadsetAcceptance {
    const val TITLE = "Acceptance checks"
    enum class Observation(val label: String) { PASSED("Passed"), FAILED("Failed"), SKIPPED("Skipped") }
    enum class Signal(val label: String) {
        APPROVAL_ARMED("Spoken decision armed for the focused dialog"),
        BACKGROUND_MIC("Background audio recorder reported ready"),
        WAKE("Wake phrase recognized"),
        SLEEP("Sleep command recognized"),
        STATUS("Local status command recognized"),
        STOP("Stop command recognized in background"),
        MIC_OFF("Background voice stopped"),
        MEDIA_STARTED("Scoped media navigation began"),
        MEDIA_STOPPED("Scoped media task stopped by request"),
        PLAYER_CONTROL_CHANGED("Same player window exposed the opposite playback control")
    }
    data class Check(val title: String, val instructions: String, val signals: Set<Signal> = emptySet())
    private val checks = listOf(
        Check("Panel voice and approval",
            "In the panel, enable Voice Mode and native app tools. Require approval on the composer, then say Open YouTube. " +
                "Listen for the specific request, then say Deny. Verify YouTube did not open. Repeat with Approve and confirm the native app opens.",
            setOf(Signal.APPROVAL_ARMED)),
        Check("Wake and sleep in another app",
            "In Permissions, enable Background voice for this session. Bring YouTube, Stremio or the browser into focus. " +
                "Say Hey Assistant, then Status after the prompt. Say Go to sleep, try Status again and check that it is ignored. " +
                "Observe the microphone indicator independently of the spoken reply.",
            setOf(Signal.BACKGROUND_MIC, Signal.WAKE, Signal.STATUS, Signal.SLEEP)),
        Check("YouTube search, playback and cancellation",
            "Enable the optional media service if Horizon Settings offers it. Say Search YouTube for solar system, then verify the results. " +
                "Say Play a video about the solar system on YouTube and verify actual playback. Repeat the search and say Stop everything " +
                "during navigation, then verify further actions stopped and listen to which effects already happened.",
            setOf(Signal.MEDIA_STARTED, Signal.MEDIA_STOPPED, Signal.STOP)),
        Check("Stremio native search",
            "Try a title search in native Stremio and verify the title in the real results. Use Skip if the app is missing.",
            setOf(Signal.MEDIA_STARTED)),
        Check("Netflix native search",
            "Try a title search in native Netflix and verify the title using your existing access. Use Skip if the app is missing.",
            setOf(Signal.MEDIA_STARTED)),
        Check("Pause and Resume",
            "With supported native media playing, enable media navigation and Background voice. In Ask mode, wake voice and say Pause. " +
                "Listen for the app-specific request and say Deny. Confirm playback continues. Repeat and Approve, then check that playback stops. " +
                "Request Resume, switch apps before approving and verify the original player stays paused. Return and try a fresh Resume.",
            setOf(Signal.APPROVAL_ARMED, Signal.PLAYER_CONTROL_CHANGED)),
        Check("Separate immersive app",
            "Open a separate immersive game and say Hey Assistant, then Status. Check whether the wake reply, status reply, " +
                "microphone indicator and avatar are present. Report those four observations separately when sharing results.",
            setOf(Signal.BACKGROUND_MIC, Signal.WAKE, Signal.STATUS)),
        Check("Screen-capture consent",
            "Open Vision, choose a non-sensitive app in the system capture prompt, verify the local preview, then discard it. " +
                "Try again and deny the system prompt. Confirm capture was cancelled."),
        Check("Stop listening and return to panel",
            "Enable Background voice again if needed, switch to another app and say Stop listening. Verify the microphone indicator clears " +
                "and Hey Assistant has no effect. Return to the panel and confirm its local Voice Mode is available.",
            setOf(Signal.BACKGROUND_MIC, Signal.MIC_OFF))
    )
    private val outcomes = mutableListOf<Observation>()
    private val signals = List(checks.size) { linkedSetOf<Signal>() }
    private var opened = false

    val step get() = outcomes.size
    val total get() = checks.size
    fun current() = checks.getOrNull(step)
    fun begin() { opened = true }

    fun note(signal: Signal) {
        if (opened && current()?.signals?.contains(signal) == true) signals[step].add(signal)
    }

    fun confirm(expectedStep: Int, outcome: Observation): Boolean {
        if (!opened || expectedStep != step || current() == null) return false
        outcomes.add(outcome)
        return true
    }

    fun observedSignals() = signals.getOrNull(step).orEmpty().joinToString(", ") { it.label }

    fun report(): String = checks.mapIndexed { index, check ->
        val outcome = outcomes.getOrNull(index)?.label ?: "Pending"
        val evidence = signals[index].joinToString(", ") { it.label }.ifEmpty { "None recorded" }
        "${check.title}\nUser observation: $outcome\nApp events: $evidence"
    }.joinToString("\n\n", prefix = "Quest Assistant headset checks\n\n")
}
