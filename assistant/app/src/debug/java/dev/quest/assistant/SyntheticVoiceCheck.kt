package dev.quest.assistant

import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioManager
import android.os.Bundle
import android.os.SystemClock
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * USB instrumentation restarts the app. Use only on an idle, verified candidate.
 * Generated PCM, no microphone, user text, history, tools, input or grant changes.
 * Only the explicit plan job may send a verified fixed prompt to the selected plan.
 */
class SyntheticVoiceCheck : Instrumentation() {
    private val report = Bundle()
    private var immersive = false
    private var plan = false
    private val phrase = "Tell me about the weather tomorrow"
    private var room: RoomActivity? = null
    private lateinit var audio: AudioManager
    private val session get() = AssistantSession
    private var stage = "setup"

    override fun onCreate(arguments: Bundle?) {
        super.onCreate(arguments)
        when (arguments?.getString("job")) {
            "synthetic-room-voice" -> immersive = true
            "synthetic-room-plan" -> { immersive = true; plan = true }
            "synthetic-voice" -> Unit
            else -> return finish(Activity.RESULT_CANCELED, Bundle())
        }
        start()
    }

    // Keep exceptions on the instrumentation thread and never print their messages.
    private fun <T> main(block: () -> T): T {
        var result: Result<T>? = null
        runOnMainSync { result = runCatching(block) }
        return checkNotNull(result).getOrThrow()
    }

    private fun idle() = (!immersive || room?.inputReady() == true) &&
        !session.busy && !session.voiceModeActive && !BackgroundVoiceService.enabled() &&
        !VoiceNavigation.reservesMicrophone()

    private fun outputAvailable() = audio.mode == AudioManager.MODE_NORMAL &&
        !audio.isStreamMute(AudioManager.STREAM_MUSIC) && audio.getStreamVolume(AudioManager.STREAM_MUSIC) > 0 &&
        audio.activeRecordingConfigurations.isEmpty()

    private fun enterRoom() {
        stage = "room_launch"
        val monitor = addMonitor(RoomActivity::class.java.name, null, false)
        try {
            targetContext.startActivity(Intent(targetContext, RoomActivity::class.java)
                .setAction(Intent.ACTION_MAIN).addCategory("com.oculus.intent.category.VR")
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            room = monitor.waitForActivityWithTimeout(10_000L) as? RoomActivity ?: error(stage)
        } finally {
            removeMonitor(monitor)
        }
        // Library can temporarily retain focus. Never touch a system window.
        stage = "room_focus"
        sendStatus(1, Bundle().apply { putString("voice_wait", stage) })
        val deadline = SystemClock.elapsedRealtime() + 25_000L
        var readySince = 0L
        while (SystemClock.elapsedRealtime() < deadline) {
            if (main { idle() }) {
                val now = SystemClock.elapsedRealtime()
                if (readySince == 0L) readySince = now
                if (now - readySince >= 1_500L) {
                    report.putBoolean("xr_ready", true)
                    return
                }
            } else readySince = 0L
            SystemClock.sleep(100)
        }
        error(stage)
    }

    private fun media(label: String): Boolean {
        val raw = ContinuousVoice.playing(targetContext)
        val playing = room?.mediaPlaying() ?: raw
        val matched = room?.sceneMixerOnly() == true
        report.putBoolean("raw_$label", raw)
        report.putBoolean("mixer_$label", matched)
        val unknown = audio.activePlaybackConfigurations.any {
            it.audioAttributes.usage == AudioAttributes.USAGE_MEDIA &&
                it.audioAttributes.contentType == AudioAttributes.CONTENT_TYPE_UNKNOWN
        }
        report.putBoolean("media_$label", playing)
        report.putBoolean("unknown_$label", unknown)
        return playing || ((raw || unknown) && !(matched && unknown))
    }

    private fun prompt(current: () -> Boolean): Boolean {
        stage = "model"
        check(QuietNative.prepare(QuietSpeechCapture.modelPath(targetContext)))
        stage = "decode"
        // Share the single Flite worker even if Rosie has begun warming up.
        val rendered = CompletableFuture<ShortArray?>()
        OfflineSpeech.testDialogue(listOf(phrase)) { rendered.complete(it.singleOrNull()) }
        val samples = checkNotNull(rendered.get(10, TimeUnit.SECONDS))
        val clip = ShortArray(maxOf(32_000, samples.size + 9_600))
        val heard = try {
            check(samples.isNotEmpty() && clip.size <= 64_000)
            samples.copyInto(clip, 4_800)
            val start = SystemClock.elapsedRealtime()
            var uiWait = 0L
            var fallback = false
            val value = QuietDecoder.decode(clip, false, false, true, cancelled = {
                val checkAt = SystemClock.elapsedRealtime()
                val stale = !main(current)
                uiWait += SystemClock.elapsedRealtime() - checkAt
                stale
            }, measureFallback = { fallback = true })
            report.putLong("decode_ms", SystemClock.elapsedRealtime() - start)
            report.putLong("scope_ms", uiWait)
            report.putInt("workers", QuietNative.lastWorkers())
            report.putBoolean("fallback", fallback)
            value
        } finally {
            samples.fill(0)
            clip.fill(0)
        }
        val exact = heard != null && MediaRules.normalized(heard.text) == MediaRules.normalized(phrase)
        val allowed = main { room?.voice?.canConverse() ?: !immersive }
        val nearby = room?.mediaPlaying() ?: ContinuousVoice.playing(targetContext)
        val turn = VoiceTurnRouter.route(heard, modal = false, busy = false, conversation = allowed, media = nearby)
        report.putBoolean("exact", exact)
        report.putBoolean("prompt", turn is VoiceTurn.Prompt)
        val accepted = ContinuousVoice.accept(heard, nearby, false, "")
        report.putBoolean("continuous", accepted)
        return exact && turn is VoiceTurn.Prompt && accepted && !nearby
    }

    // No saved thread, supplied text, tools, retry, or API fallback. The decoded
    // prompt must match exactly before this optional network test is allowed.
    private fun planReply(current: () -> Boolean): String {
        stage = "plan_access"
        val owner = main {
            check(current() && session.canChat() && session.accessPreferences.voiceReplies)
            check(session.policy == "optional")
            check(SubmissionPolicy.canSend(session.policy, session.account?.enabled == true,
                session.creditsVerified, session.selectedModel != null, session.busy, phrase))
            Triple(requireNotNull(session.account).id, requireNotNull(session.selectedModel), session.effort)
        }
        val client = PlanClient(targetContext)
        check(client.current()?.id == owner.first)
        val question = org.json.JSONArray().put(org.json.JSONObject().put("role","user").put("content",phrase))
        val expected = "Please tell me which city you mean."
        val instruction = "If asked about a weather forecast, respond with exactly: " + expected +
            " Otherwise respond with only the word Other."
        val cancelled = java.util.concurrent.atomic.AtomicBoolean()
        val result = CompletableFuture<String>()
        stage = "plan_response"
        val start = SystemClock.elapsedRealtime()
        val deadline = start + 30_000L
        val worker = Thread {
            try {
                result.complete(client.respond(owner.second, owner.third, instruction, question, cancelled) {})
            } catch (_: Exception) { result.complete("") }
        }
        worker.start()
        try {
            while (!result.isDone) {
                check(SystemClock.elapsedRealtime() < deadline && outputAvailable() &&
                    main { current() && session.canChat() && session.account?.id == owner.first &&
                        session.selectedModel == owner.second && room?.mediaPlaying() == false })
                SystemClock.sleep(100)
            }
            val reply = result.get().trim()
            report.putLong("plan_ms", SystemClock.elapsedRealtime() - start)
            check(reply.isNotEmpty())
            stage = "plan_match"
            check(MediaRules.normalized(reply) == MediaRules.normalized(expected))
            report.putBoolean("plan_match", true)
            return reply
        } finally {
            cancelled.set(true)
            if (!result.isDone) client.cancelResponse()
        }
    }

    private fun preview(current: () -> Boolean, routed: Boolean) {
        val response = if (plan) {
            check(routed)
            planReply(current)
        } else if (routed) "This is a test of my offline voice." else RosieEnglish.PREVIEW
        stage = "playback"
        val activeRoom = main { room?.voice }
        val voice = if (activeRoom == null) OfflineSpeech(targetContext) else null
        val done = AtomicReference<Boolean?>(null)
        val start = SystemClock.elapsedRealtime()
        var first = -1L
        var latest = 0L
        var advanced = false
        var signal = false
        var rosie = false
        var speech = false
        var heldAt: Long? = null
        try {
            main {
                check(current())
                // Still diagnose output independently when the fixture was rejected.
                val reply = response
                if (activeRoom != null) {
                    // Exercise the same new-reply observer and speech owner as a real answer.
                    // No transcript or test turn is written to history.
                    session.reportLocalReply(reply)
                    report.putBoolean("automatic", session.shouldSpeakReplies)
                    if (!session.shouldSpeakReplies) activeRoom.repeat()
                } else requireNotNull(voice).say(reply) { done.set(it) }
            }
            while (done.get() == null && SystemClock.elapsedRealtime() - start < 20_000L) {
                check(main(current) && outputAvailable())
                if (activeRoom != null) done.set(main { activeRoom.playbackCompleted })
                (activeRoom?.playbackFrame() ?: voice?.playbackFrame())?.let { frame ->
                    if (first < 0L) {
                        first = frame.positionMs
                        report.putLong("first_frame_ms", SystemClock.elapsedRealtime() - start)
                        report.putLong("duration_ms", frame.durationMs)
                    }
                    latest = frame.positionMs
                    if (latest > first) advanced = true
                    if (frame.level > 0f) signal = true
                    if (frame.sampleRate == RosieEnglish.RATE) rosie = true
                    if (activeRoom != null && frame.positionMs in 150L..(frame.durationMs - 350L) && heldAt == null) {
                        main { activeRoom.holdReply(true) }
                        try {
                            SystemClock.sleep(220)
                            val paused = activeRoom.playbackFrame() == null && room?.mediaPlaying() == false &&
                                audio.activePlaybackConfigurations.none {
                                    it.audioAttributes.contentType == AudioAttributes.CONTENT_TYPE_SPEECH
                                }
                            report.putBoolean("hold", paused)
                            heldAt = frame.positionMs
                        } finally {
                            main { activeRoom.holdReply(false) }
                        }
                    } else if (heldAt?.let { frame.positionMs > it + 100L } == true) {
                        report.putBoolean("resume", true)
                    }
                    if (!speech) speech = audio.activePlaybackConfigurations.any {
                        it.audioAttributes.usage == AudioAttributes.USAGE_MEDIA &&
                            it.audioAttributes.contentType == AudioAttributes.CONTENT_TYPE_SPEECH
                    }
                }
                SystemClock.sleep(40)
            }
        } finally {
            main { voice?.shutdown() }
            report.putLong("elapsed_ms", SystemClock.elapsedRealtime() - start)
            report.putLong("position_ms", latest)
            report.putBoolean("rosie", rosie)
            report.putBoolean("signal", signal)
            report.putBoolean("speech_track", speech)
            report.putBoolean("advanced", advanced)
            report.putBoolean("completed", done.get() == true)
        }
        stage = "settle"
        SystemClock.sleep(1_500)
        check(!media("after") && main(current) && outputAvailable())
        stage = "playback_evidence"
        check(done.get() == true && rosie && signal && advanced && speech)
        if (immersive) check(report.getBoolean("hold") && report.getBoolean("resume"))
    }

    override fun onStart() {
        try {
            report.putBoolean("room", immersive)
            audio = requireNotNull(targetContext.getSystemService(AudioManager::class.java))
            main { session.init(targetContext) }
            stage = "idle"
            check(outputAvailable() && !media("initial"))
            if (immersive) enterRoom()
            else {
                // An existing account opens its encrypted history on a worker.
                // Standalone instrumentation has no activity startup to wait for it.
                val deadline = SystemClock.elapsedRealtime() + 5_000L
                while (main { session.busy }) {
                    check(SystemClock.elapsedRealtime() < deadline && outputAvailable())
                    SystemClock.sleep(40)
                }
                check(outputAvailable() && !media("initial"))
            }
            stage = "scope"
            val operation = main {
                check(idle())
                session.operationToken()
            }
            val epoch = main { session.nativePermissionEpoch }
            val mode = main { session.mode }
            val current = {
                idle() && session.mode == mode && session.operationToken() == operation &&
                    session.nativePermissionEpoch == epoch
            }
            report.putBoolean("chat_ready", main { session.canChat() })
            stage = "media_before"
            check(!media("before") && outputAvailable())
            val routed = prompt(current)
            stage = "output_disabled"
            check(main { session.accessPreferences.voiceReplies })
            stage = "media_at_reply"
            check(!media("at_reply") && outputAvailable())
            preview(current, routed)
            stage = "prompt_evidence"
            check(routed)
            stage = "verified"
        } catch (_: Exception) {
            // Report the closed stage only.
        } catch (_: LinkageError) {
            stage = "engine_unavailable"
        } finally {
            main { room?.finish() }
            report.putString("voice_probe", stage)
            finish(if (stage == "verified") Activity.RESULT_OK else Activity.RESULT_CANCELED, report)
        }
    }
}
