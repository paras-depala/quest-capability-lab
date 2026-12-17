package dev.quest.assistant

import android.Manifest
import android.content.pm.PackageManager
import android.os.SystemClock
import android.view.View

/** The XR surface owns foreground audio only while no continuous service or focused panel does. */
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
    private var permissionRequest = false
    private var voiceTurn = false
    private var before = 0L
    private var resultSeen = session.replySerial
    private val service get() = BackgroundVoiceService.enabled()
    private fun foreground() = attached && focused() && !VoiceNavigation.panelInFront()
    private fun granted() = room.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
    private fun local() = listening && foreground() && !service && session.voiceModeActive && session.microphoneAllowed
    private fun context() = listOf(focusTicket(), session.account?.id, session.activeThreadId(), session.nativePermissionEpoch).joinToString("|")
    private fun captureKey() = listOf(owners.generation, context(), session.mode, session.operationToken(), session.replySerial, ticket).joinToString("|")
    private val spatial: (UiSpeech) -> Boolean = { foreground() && it.verb in setOf("click", "read", "open media") && control(it, false) }
    private val refresh: () -> Unit = { sync(); changed() }
    private val nav: VoiceNavigation = VoiceNavigation(
        room, ::local, { false }, { !foreground() || voiceApproval() || VisionCapture.capturing() || session.mediaSettingsOpen },
        ::report, control, rootOverride = root,
        conversation = { submit(it, true) }, canConverse = ::canConverse,
        media = { text, request, review -> submit(text, true, request, review) },
        busy = { session.busy }, contextKey = ::captureKey,
        state = {
            state = it
            if (it == "Hearing speech…" || it.startsWith("Listening") && MicrophoneIssue.retryable(detail)) detail = ""
            changed()
        },
        playback = { speaking },
        spokenText = { if (speaking || SystemClock.elapsedRealtime() < echoUntil) words else "" },
        holdReply = ::holdReply, cutReply = ::silence, mediaPlaying = room::mediaPlaying
    )
    private val approvals: VoiceApprovals = VoiceApprovals(room, ::foreground,
        { local() && session.voiceApprovalAllowed }, { false },
        { nav.suspendAudio(); silence() }, ::report, ::report, nav::register, ::stop)
    private fun voiceApproval() = approvals.isActive()
    private val shell = PrivilegedAppControl(room, { foreground() && session.shellToolsAllowed }, ::report)
    private val actions = HeadsetActions(room, nav::register)
    private val tools = LocalActionController(room, actions, approvals, shell)

    fun attach() {
        attached = true
        VoiceNavigation.roomRefresh = refresh
        session.subscribe(refresh)
        BackgroundVoiceService.observePanel(refresh)
    }

    fun detach() {
        if (!attached) return
        attached = false
        if (VoiceNavigation.roomRefresh === refresh) VoiceNavigation.roomRefresh = null
        BackgroundVoiceService.forgetPanel(refresh)
        session.unsubscribe(refresh)
        sync()
    }

    fun destroy() {
        detach()
        nav.destroy()
        approvals.destroy()
        shell.destroy()
        speech.shutdown()
    }

    fun sync() {
        val active = foreground()
        val serial = session.replySerial
        val old = owners.generation
        val identity = context()
        owners.update(active, service, identity, serial)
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
                if (!service && session.shouldSpeakReplies) speech.warmUp()
            }
        }
        val enabled = session.voiceModeActive && session.microphoneAllowed
        BackgroundVoiceService.bindRoom(spatial, ::heard, room::mediaPlaying,
            if (active && service && enabled) identity + "|" + session.mode else null)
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
        if (serial != resultSeen) {
            resultSeen = serial
            if (session.lastReply.isNotBlank()) detail = session.lastReply.take(140)
        }
        if (owners.claim(serial, session.shouldSpeakReplies && !voiceApproval(), session::claimSpokenReply)) {
            say(session.spokenReply)
        }
        if (!session.busy) speech.discardOpening()
    }

    val canStop get() = session.voiceModeActive && (service || granted() && !nav.needsRestart())
    fun toggle() {
        if (!foreground() || permissionRequest) return
        if (canStop) { stopListening(); return }
        if (!session.voiceEnabled) { report("Enable Voice Mode in Custom access in the full window."); return }
        if (session.busy || !session.startRosieSession()) return
        if (!granted()) {
            permissionRequest = true
            room.requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 34)
        } else nav.enable()
        changed()
    }

    fun permissionResult(allowed: Boolean) {
        if (!permissionRequest) return
        permissionRequest = false
        if (!allowed || !granted()) {
            session.setVoiceMode(false)
            report("Microphone permission needed. You can still type.")
        } else if (session.voiceModeActive) { sync(); nav.enable() }
    }

    fun stopListening() {
        stop()
        session.setVoiceMode(false)
        report("Microphone off")
    }

    fun stop() {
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
        ticket++
        if (speaking) echoUntil = SystemClock.elapsedRealtime() + 1800L
        speaking = false
        speech.stop()
    }

    fun repeat() {
        if (!foreground() || session.busy || session.lastReply.isBlank()) return
        if (service) BackgroundVoiceService.repeatInRoom(session.lastReply) else say(session.lastReply, explicit = true)
    }

    private var explicitRead = false
    private fun say(text: String, explicit: Boolean = false) {
        if (text.isBlank() || !foreground() || service) return
        nav.suspendAudio()
        silence()
        explicitRead = explicit
        words = text
        speaking = true
        playbackCompleted = null
        val id = ticket
        changed()
        speech.say(text) { ok ->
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
        if (speaking && foreground() && !service) speech.hold(hold)
    }

    fun canConverse() = foreground() && session.policy != null
    fun playbackFrame() = if (service) BackgroundVoiceService.playbackFrame() else speech.playbackFrame()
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
            permissionRequest -> "Waiting for microphone permission"
            session.voiceModeActive && !granted() -> "Microphone permission needed"
            service -> BackgroundVoiceService.panelDetail() ?: "Starting voice…"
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

    fun launch(request: MediaLaunch): Boolean {
        if (!foreground() || session.busy || voiceApproval()) return false
        if (!session.appsPreauthorized) return unavailable("App access is off in Custom access.")
        val result = InstalledApps(room).openMedia(request)
        session.reportLocalReply(result.detail)
        return result.successful
    }

    private fun unavailable(message: String): Boolean {
        session.reportLocalReply(message)
        return false
    }

    // Never put recognized words in the editor. A typed draft remains private even
    // when a simultaneous spoken turn creates the first conversation thread.
    fun submit(text: String, spoken: Boolean, media: MediaRequest? = null, reviewFirst: Boolean = false): Boolean {
        if (!foreground() || session.busy || text.isBlank() || voiceApproval() ||
            spoken && (!local() || !granted())) return false
        if (spoken) heard(text) else detail = ""
        if (reviewFirst) return unavailable("Please repeat the app name and what to play.")
        val generation = owners.generation
        val epoch = session.nativePermissionEpoch
        val scope = { foreground() && generation == owners.generation && epoch == session.nativePermissionEpoch &&
            (!spoken || local() && granted()) }
        nav.suspendAudio()
        silence()
        if (service) BackgroundVoiceService.yieldAudio()
        QuestCommand.parse(text)?.let {
            session.runQuestCommand(it, room, scope = scope)
            return true
        }
        MediaLaunch.parse(text)?.let { return launch(it) }
        if (QuestSettingsTool.pages(text).isEmpty()) {
            val step = session.playerAnswer(text) ?: MediaConversation.parse(text)
            if (step != null) {
                if (!session.canFollow(step)) return unavailable("Check app and media access in Custom access.")
                session.followMedia(text, step, spoken) {
                    if (step is MediaConversation.Resize) scope()
                    else session.nativePermissionEpoch == epoch && (!spoken || session.voiceModeActive)
                }
                return true
            }
            val request = media ?: session.movieChoice(text) ?: MediaRules.parse(text)
            if (request != null) {
                if (request.confirmAppName) return unavailable("Which app should I use? Please repeat the request with its name.")
                if (!session.mediaPreauthorized) return unavailable("Check app and media access in Custom access.")
                val apps = InstalledApps(room)
                val launcher = apps.mediaLauncher(request.app, request.stremio2DOnly)
                val target = launcher.target ?: run { report(launcher.detail); return false }
                if (!MediaNavigation.available()) { report("Enable media accessibility in the full window."); return false }
                return session.startMedia(text, request, target, spokenRequest = spoken) { apps.launch(target) }
            }
        }
        if (!session.canChat()) { report("Open the full window to finish ChatGPT setup."); return false }
        val elevated = session.shellToolsAllowed && shell.ready()
        val executor = if (session.nativeToolsAllowed) tools.bind(false,
            session.installedAppsAllowed, elevated, session.allActionsPreauthorized) {
            // LocalActionController checks the focused owner until dispatch. The
            // requested media window may then take XR focus during verification.
            session.nativePermissionEpoch == epoch && session.nativeToolsAllowed && session.creditsVerified &&
                (!spoken || session.voiceModeActive && granted())
        } ?: return unavailable("The room is no longer active. Please try again.") else null
        before = session.replySerial
        voiceTurn = true
        // Prepare audio silently while the answer streams. Only an exact opening
        // of a completed, claimed reply may play, and only for this room owner.
        val started = session.send(text, executor, elevated, spokenRequest = spoken, onOpening = { part ->
            if (scope() && !service && !voiceApproval() && session.shouldSpeakReplies)
                speech.prepareOpening(part)
        })
        if (!started) { voiceTurn = false; report(session.status) }
        else android.util.Log.i("QuestRoom", if (spoken) "request=voice" else "request=typed")
        return started
    }
}
