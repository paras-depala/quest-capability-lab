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
 * Fixed generated PCM and a fixed local response. No microphone, user text, chat
 * submission, app command, system input, volume adjustment or permission request.
 */
class SyntheticVoiceCheck : Instrumentation() {
    private val report = Bundle()
    private var immersive = false
    private var room: RoomActivity? = null
    private lateinit var audio: AudioManager
    private val session get() = AssistantSession
    private var stage = "setup"

    override fun onCreate(arguments: Bundle?) {
        super.onCreate(arguments)
        when (arguments?.getString("job")) {
            "synthetic-room-voice" -> immersive = true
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
        val playing = ContinuousVoice.playing(targetContext)
        val unknown = audio.activePlaybackConfigurations.any {
            it.audioAttributes.usage == AudioAttributes.USAGE_MEDIA &&
                it.audioAttributes.contentType == AudioAttributes.CONTENT_TYPE_UNKNOWN
        }
        report.putBoolean("media_$label", playing)
        report.putBoolean("unknown_$label", unknown)
        return playing || unknown
    }

    private fun prompt(current: () -> Boolean): Boolean {
        stage = "model"
        check(QuietNative.prepare(QuietSpeechCapture.modelPath(targetContext)))
        stage = "decode"
        val phrase = "Tell me about the weather tomorrow"
        // Share the single Flite worker even if Rosie has begun warming up.
        val rendered = CompletableFuture<ShortArray?>()
        OfflineSpeech.testDialogue(listOf(phrase)) { rendered.complete(it.singleOrNull()) }
        val samples = checkNotNull(rendered.get(10, TimeUnit.SECONDS))
        val clip = ShortArray(maxOf(32_000, samples.size + 9_600))
        val heard = try {
            check(samples.isNotEmpty() && clip.size <= 64_000)
            samples.copyInto(clip, 4_800)
            val start = SystemClock.elapsedRealtime()
            val value = QuietDecoder.decode(clip, false, false, true, { !main(current) })
            report.putLong("decode_ms", SystemClock.elapsedRealtime() - start)
            value
        } finally {
            samples.fill(0)
            clip.fill(0)
        }
        val exact = heard != null && MediaRules.normalized(heard.text) == MediaRules.normalized(phrase)
        val allowed = main { room?.voice?.canConverse() ?: !immersive }
        val turn = VoiceTurnRouter.route(heard, modal = false, busy = false, conversation = allowed)
        report.putBoolean("exact", exact)
        report.putBoolean("prompt", turn is VoiceTurn.Prompt)
        report.putBoolean("continuous", ContinuousVoice.accept(heard, false, false, ""))
        return exact && turn is VoiceTurn.Prompt
    }

    private fun preview(current: () -> Boolean, routed: Boolean) {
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
        try {
            main {
                check(current())
                // Still diagnose output independently when the fixture was rejected.
                val reply = if (routed) "This is a test of my offline voice." else RosieEnglish.PREVIEW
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
        check(done.get() == true && rosie && signal && advanced)
    }

    override fun onStart() {
        try {
            report.putBoolean("room", immersive)
            audio = requireNotNull(targetContext.getSystemService(AudioManager::class.java))
            main { session.init(targetContext) }
            stage = "idle"
            check(outputAvailable() && !media("initial"))
            if (immersive) enterRoom()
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
