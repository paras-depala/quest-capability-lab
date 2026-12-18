package dev.quest.assistant

import android.os.SystemClock
import android.view.View

/** The same foreground listener as the window, gated by the XR focus interval. */
internal class RoomVoice(
    private val room: RoomActivity,
    root: () -> View?,
    private val focused: () -> Boolean,
    private val focusTicket: () -> Long?,
    private val control: (UiSpeech, Boolean) -> Boolean,
    private val showConversation: () -> Unit,
    private val changed: () -> Unit
) {
    private val session = AssistantSession
    private val owners = RoomVoiceState()
    private val speech = OfflineSpeech(room)
    private var listening = false
    private var speaking = false
    var playbackCompleted: Boolean? = null
        private set
    private var ticket = 0L
    private var words = ""
    private var echoUntil = 0L
    private var state = ""
    private var detail = ""
    private var attached = false
    private var voiceTurn = false
    private var before = 0L
    private var resultSeen = session.replySerial
    private fun foreground() = attached && focused() && !VoiceNavigation.panelInFront()
    private fun granted() = voiceStart.granted()
    private fun local() = listening && foreground() && session.voiceModeActive && session.microphoneAllowed
    private fun context() = listOf(focusTicket(), session.account?.id, session.activeThreadId(), session.nativePermissionEpoch).joinToString("|")
    private fun captureKey() = listOf(owners.generation, context(), session.mode, session.operationToken(), session.replySerial, ticket, room.draftRevision()).joinToString("|")
    private val refresh: () -> Unit = { sync(); changed() }
    private val nav: VoiceNavigation = VoiceNavigation(
        room, ::local, { false }, { !foreground() || voiceApproval() || VisionCapture.capturing() || session.mediaSettingsOpen },
        ::report, control, rootOverride = root,
        conversation = { submit(it, true) }, canConverse = ::canConverse,
        media = { text, request, review -> submit(text, true, request, review) },
        busy = { session.busy && !streamingStory() }, contextKey = ::captureKey,
        interruptOnly = ::restrictedTurn,
        state = {
            state = it
            if (it == "Hearing speech…" || it.startsWith("Listening") && MicrophoneIssue.retryable(detail)) detail = ""
            changed()
        },
        playback = { speaking },
        spokenText = { if (speaking || SystemClock.elapsedRealtime() < echoUntil) words else "" },
        holdReply = ::holdReply, cutReply = ::interruptReply, mediaPlaying = room::mediaPlaying
    )
    private val voiceStart = VoiceStartController(room, 34, ::foreground, nav::enable, ::report, changed)
    private val approvals: VoiceApprovals = VoiceApprovals(room, ::foreground,
        { local() && session.voiceApprovalAllowed }, { false },
        { nav.suspendAudio(); silence() }, ::report, ::report, nav::register, ::stop)
    private fun voiceApproval() = approvals.isActive()
    private val shell = PrivilegedAppControl { foreground() && session.shellToolsAllowed && session.closeAppsAllowed }
    private val actions = HeadsetActions(room, nav::register)
    private val tools = LocalActionController(room, actions, approvals, shell)
    private val requests = ForegroundRequests(room, tools, shell, ::foreground,
        blocked = { voiceApproval() || VisionCapture.capturing() || session.mediaSettingsOpen },
        quiet = { nav.suspendAudio(); silence() }, navigate = { control(it, false) },
        prepareOpening = { speech.prepareOpening(it) })
    private var narration: Narration? = null
    private var readingToken = -1L
    private var storyCompleted = false
    private fun streamingStory() = narration != null && readingToken == session.operationToken() &&
        readingToken == session.narrationToken
    private fun restrictedTurn() = session.busy && !streamingStory() || tools.hasPendingAction()
    private fun interruptReply() {
        val token = readingToken
        silence()
        if (token >= 0L && session.busy) session.interruptNarration(token)
    }

    fun attach() {
        attached = true
        VoiceNavigation.roomRefresh = refresh
        session.subscribe(refresh)
    }

    fun detach() {
        if (!attached) return
        attached = false
        if (VoiceNavigation.roomRefresh === refresh) VoiceNavigation.roomRefresh = null
        session.unsubscribe(refresh)
        sync()
    }

    fun destroy() {
        voiceStart.destroy()
        detach()
        nav.destroy()
        approvals.destroy()
        shell.destroy()
        speech.shutdown()
    }

    fun sync() {
        voiceStart.sync()
        val active = foreground()
        val serial = session.replySerial
        val old = owners.generation
        val identity = context()
        owners.update(attached && focused(), VoiceNavigation.panelInFront(), identity, serial)
        if (old != owners.generation) {
            voiceTurn = false
            resultSeen = serial
            detail = ""
            speech.discardOpening()
            silence()
            nav.pause()
            listening = false
            approvals.stopAll()
            tools.onPause()
            actions.dismissMessage()
            shell.onPause()
            if (active) {
                tools.onResume()
                shell.onResume()
                if (session.shouldSpeakReplies) speech.warmUp()
            }
        }
        val enabled = session.voiceModeActive && session.microphoneAllowed
        val next = owners.localMic(enabled, granted())
        if (listening != next) {
            listening = next
            if (next) nav.resume() else nav.pause()
        }
        if (!active) return
        if (!session.shouldSpeakReplies || voiceApproval()) speech.discardOpening()
        if (!session.shouldSpeakReplies && speaking && !explicitRead) silence()
        if (voiceTurn && !session.busy) {
            voiceTurn = false
            if (before == serial) report(session.status.removeSuffix(" Draft retained in the composer."))
        }
        val canRead = session.shouldSpeakReplies && !voiceApproval()
        if (narration != null && (!canRead || !streamingStory() ||
                session.busy && session.draftAnswer.isBlank() ||
                !session.busy && serial == resultSeen && !storyCompleted)) silence()
        if (canRead && session.busy && session.narrationToken == session.operationToken() &&
            session.draftAnswer.isNotBlank()) {
            val text = session.draftAnswer
            if (narration == null && Narration.boundary(text, true, false) > 0) {
                say(text, feed = Narration().apply { update(text) })
            } else if (streamingStory()) {
                words = text
                narration?.update(text)
            }
        }
        if (serial != resultSeen) {
            resultSeen = serial
            if (session.lastReply.isNotBlank()) detail = session.lastReply.take(140)
        }
        if (owners.claim(serial, canRead, session::claimSpokenReply)) {
            if (streamingStory() && !session.busy && session.lastReply.startsWith(words)) {
                storyCompleted = true
                words = session.lastReply
                narration?.update(words, complete = true)
            } else say(session.spokenReply)
        }
        if (!session.busy) speech.discardOpening()
    }

    val canStop get() = session.voiceModeActive && !voiceStart.promptOpen && granted() && !nav.needsRestart()
    fun toggle() {
        if (!foreground() || voiceStart.promptOpen) return
        if (canStop) { stopListening(); return }
        if (!session.voiceEnabled) { report("Enable Voice Mode in Permissions in the full window."); return }
        voiceStart.start()
    }

    fun permissionResult() = voiceStart.permissionResult()

    fun stopListening() {
        stop()
        session.setVoiceMode(false)
        report("Microphone off")
    }

    fun stop() {
        voiceStart.cancel()
        voiceTurn = false
        speech.discardOpening()
        nav.suspendAudio()
        silence()
        BackgroundVoiceService.yieldAudio()
        tools.cancelPending()
        approvals.stopAll()
        session.cancel()
        session.setMotion("Stationary")
        report("Stopped")
    }

    private fun silence() {
        narration = null
        readingToken = -1L
        storyCompleted = false
        ticket++
        if (speaking) echoUntil = SystemClock.elapsedRealtime() + 1800L
        speaking = false
        speech.stop()
    }

    fun repeat() {
        if (!foreground() || session.busy || session.lastReply.isBlank()) return
        say(session.lastReply, explicit = true)
    }

    private var explicitRead = false
    private fun say(text: String, explicit: Boolean = false, feed: Narration? = null) {
        if (text.isBlank() || !foreground()) return
        nav.suspendAudio()
        silence()
        if (feed != null) {
            narration = feed
            readingToken = session.operationToken()
        }
        explicitRead = explicit
        words = text
        speaking = true
        playbackCompleted = null
        val id = ticket
        changed()
        speech.say(text, feed) { ok ->
            if (ticket == id) {
                playbackCompleted = ok
                silence()
                nav.suspendAudio()
                if (!ok) report("Offline speech unavailable. Read the reply in Conversation.")
                changed()
            }
        }
    }

    internal fun holdReply(hold: Boolean) {
        if (speaking && foreground()) speech.hold(hold)
    }

    fun canConverse() = foreground() && session.policy != null
    fun playbackFrame() = speech.playbackFrame()
    private fun report(message: String) {
        detail = message.take(180)
        changed()
    }

    private fun heard(text: String) {
        if (!foreground()) return
        showConversation()
        report("Heard: " + text.take(140))
    }

    fun feedback(): String {
        val status = when {
            !foreground() -> "Room paused"
            speaking -> "Speaking"
            session.busy && session.pendingPrompt.isNotBlank() -> if (session.voiceModeActive) "Thinking… Say Stop to cancel" else "Thinking…"
            voiceStart.promptOpen -> "Waiting for Android permission"
            session.voiceModeActive && !granted() -> "Microphone permission needed"
            session.voiceModeActive -> state.ifBlank { "Starting voice…" }
            else -> "Microphone off"
        }
        val task = when {
            session.busy && session.pendingPrompt.isNotBlank() -> session.pendingPrompt.take(140)
            session.busy -> session.status
            detail.isNotBlank() -> detail
            !session.canChat() -> "Open the full window to check your connection."
            else -> ""
        }
        return if (task.isEmpty() || task == status) status else "$status\n$task"
    }

    fun launch(request: MediaLaunch) = requests.launch(request) == ForegroundRequests.Result.HANDLED

    // Recognized speech never goes through the editor, even when it holds a draft.
    fun submit(text: String, spoken: Boolean, media: MediaRequest? = null, reviewFirst: Boolean = false): Boolean {
        if (!foreground() || session.busy || text.isBlank() || voiceApproval() ||
            spoken && (!local() || !granted())) return false
        if (spoken) heard(text) else detail = ""
        before = session.replySerial
        val outcome = requests.submit(text, spoken, media, reviewFirst)
        voiceTurn = outcome == ForegroundRequests.Result.PENDING && session.busy
        if (voiceTurn) android.util.Log.i("QuestRoom", if (spoken) "request=voice" else "request=typed")
        if (outcome == ForegroundRequests.Result.DECLINED && session.replySerial == before) report(session.status)
        return outcome != ForegroundRequests.Result.DECLINED
    }
}
