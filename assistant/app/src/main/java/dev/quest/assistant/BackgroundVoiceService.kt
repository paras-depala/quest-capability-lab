package dev.quest.assistant

import android.Manifest
import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.BatteryManager
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.util.Locale

/** Session-only, local voice while the panel gives up its focused microphone slot. */
class BackgroundVoiceService : Service() {
    companion object {
        private const val CHANNEL = "background_voice"
        private const val NOTIFICATION = 231
        private const val START = "dev.quest.assistant.START_BACKGROUND_VOICE"
        private const val STOP = "dev.quest.assistant.STOP_BACKGROUND_VOICE"
        private const val GRANT = "voice_grant"
        private var nextGrant = 0L
        private var activeGrant = 0L
        private var running: BackgroundVoiceService? = null

        internal fun enabled() = activeGrant != 0L

        internal fun enable(activity: Activity) {
            if (enabled() || !activity.hasWindowFocus() || activity.isFinishing ||
                !AssistantSession.voiceModeActive || !AssistantSession.microphoneAllowed ||
                activity.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED
            ) return
            activeGrant = ++nextGrant
            try {
                activity.startForegroundService(Intent(activity, BackgroundVoiceService::class.java)
                    .setAction(START).putExtra(GRANT, activeGrant))
            } catch (_: RuntimeException) {
                activeGrant = 0L
                AssistantSession.report("Android declined background voice. Voice Mode is available in the panel.")
            }
        }

        internal fun disable(context: Context) {
            if (!enabled() && running == null) return
            activeGrant = 0L
            running?.releaseAudio()
            context.stopService(Intent(context, BackgroundVoiceService::class.java))
        }

        internal fun yieldAudio() { running?.yieldToPanel() }
    }

    private val session = AssistantSession
    private val ui = Handler(Looper.getMainLooper())
    private lateinit var window: BackgroundVoiceWindow
    private var grant = 0L
    private var capture: QuietSpeechCapture? = null
    private var captureForInterrupt = false
    private var nextCapture = 0L
    private var observedReply = 0L
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var speechTicket = 0L
    private var speaking = false
    private var notificationState = ""
    private var foreground = false
    private var receiverRegistered = false
    private val screen = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == Intent.ACTION_SCREEN_OFF) finish("Background voice ended when the screen turned off.")
        }
    }
    private val tick = object : Runnable {
        override fun run() {
            val now = SystemClock.elapsedRealtime()
            when {
                !permitted() -> finish("Background voice permission ended.")
                window.expired(now) -> finish("Background voice session expired. Re-enable it in Permissions.")
                !getSystemService(PowerManager::class.java).isInteractive -> finish("Background voice ended when the screen turned off.")
                VoiceNavigation.reservesMicrophone() || VisionCapture.capturing() -> yieldToPanel()
                else -> listenInBackground(now)
            }
            if (foreground) ui.postDelayed(this, 200)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == STOP) {
            if (foreground && permitted()) {
                session.cancel()
                session.setMotion("Stationary")
            }
            finish("Background voice stopped.")
            return START_NOT_STICKY
        }
        val requestedGrant = intent?.getLongExtra(GRANT, 0L) ?: 0L
        if (intent?.action != START || requestedGrant == 0L || requestedGrant != activeGrant) {
            if (!foreground) stopSelf(startId)
            return START_NOT_STICKY
        }
        if (foreground && grant == requestedGrant) return START_NOT_STICKY
        grant = requestedGrant
        if (!permitted()) { finish(); return START_NOT_STICKY }
        try {
            notifications().createNotificationChannel(NotificationChannel(CHANNEL, "Background voice", NotificationManager.IMPORTANCE_LOW))
            startForeground(NOTIFICATION, notification("Waiting for the assistant panel to yield the microphone"), ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
            foreground = true
            running = this
            window = BackgroundVoiceWindow(SystemClock.elapsedRealtime())
            observedReply = session.replySerial
            if (!receiverRegistered) {
                registerReceiver(screen, IntentFilter(Intent.ACTION_SCREEN_OFF), RECEIVER_NOT_EXPORTED)
                receiverRegistered = true
            }
            ui.removeCallbacks(tick)
            ui.post(tick)
        } catch (_: RuntimeException) {
            finish("Android declined background voice. Voice Mode is available in the panel.")
        }
        return START_NOT_STICKY
    }

    private fun permitted() = grant != 0L && grant == activeGrant && session.policy != null && session.voiceModeActive &&
        session.microphoneAllowed && checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    private fun canListen() = foreground && permitted() && !window.expired(SystemClock.elapsedRealtime()) &&
        getSystemService(PowerManager::class.java).isInteractive && !VoiceNavigation.reservesMicrophone() && !VisionCapture.capturing()

    private fun yieldToPanel() {
        releaseAudio()
        if (::window.isInitialized) window.sleep()
        show("Background microphone paused while Quest Assistant is in use")
    }

    private fun listenInBackground(now: Long) {
        if (session.replySerial != observedReply) {
            observedReply = session.replySerial
            if (session.claimSpokenReply(observedReply)) speak(session.lastReply)
        }
        val interruptOnly = session.busy || speaking
        if (captureForInterrupt != interruptOnly) stopCapture()
        if (capture == null && now >= nextCapture) {
            captureForInterrupt = interruptOnly
            capture = QuietSpeechCapture(applicationContext,
                ready = {
                    if (canListen()) {
                        HeadsetAcceptance.note(HeadsetAcceptance.Signal.BACKGROUND_MIC)
                        showListening()
                    }
                },
                result = { value ->
                    stopCapture()
                    nextCapture = SystemClock.elapsedRealtime() + 180
                    if (canListen()) {
                        window.accept(value, SystemClock.elapsedRealtime(), session.busy || speaking || interruptOnly)
                            ?.let(::handle)
                    }
                },
                failure = { if (foreground) finish("Background microphone became unavailable. Voice Mode is available in the panel.") },
                interruptOnly = interruptOnly,
                playback = speaking,
                requireUnsilenced = true
            ).also { it.start() }
        }
        if (speaking) show("Speaking · say Stop everything")
        else if (session.busy) show("Task running · say Stop everything")
        else if (notificationState.startsWith("Microphone listening")) showListening()
    }

    private fun showListening() {
        show(if (window.awake(SystemClock.elapsedRealtime())) "Microphone listening for local commands"
            else "Microphone listening · say Hey Assistant")
    }

    private fun handle(command: BackgroundVoiceWindow.Command) {
        when (command) {
            BackgroundVoiceWindow.Command.WAKE -> {
                HeadsetAcceptance.note(HeadsetAcceptance.Signal.WAKE)
                speak("I'm listening. Say status, switch to Work or Chat, Pause, Resume, or go to sleep.")
            }
            BackgroundVoiceWindow.Command.SLEEP -> {
                HeadsetAcceptance.note(HeadsetAcceptance.Signal.SLEEP)
                speak("Sleeping. Say Hey Assistant to wake me.")
            }
            BackgroundVoiceWindow.Command.STOP -> {
                HeadsetAcceptance.note(HeadsetAcceptance.Signal.STOP)
                stopSpeech()
                val prior = session.replySerial
                session.cancel()
                session.setMotion("Stationary")
                val result = if (session.replySerial != prior && session.claimSpokenReply(session.replySerial)) {
                    observedReply = session.replySerial
                    session.lastReply
                } else "Stopped. Say Hey Assistant to wake me."
                speak(result)
            }
            BackgroundVoiceWindow.Command.OFF -> {
                HeadsetAcceptance.note(HeadsetAcceptance.Signal.MIC_OFF)
                finish("Background voice stopped. Open the panel to enable it again.")
            }
            BackgroundVoiceWindow.Command.STATUS -> {
                HeadsetAcceptance.note(HeadsetAcceptance.Signal.STATUS)
                val battery = getSystemService(BatteryManager::class.java)
                    ?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)?.takeIf { it in 0..100 }
                speak(if (battery != null) "Battery $battery percent. ${session.mode} selected."
                    else "Battery level unavailable. ${session.mode} selected.")
            }
            BackgroundVoiceWindow.Command.CHAT -> select("Chat")
            BackgroundVoiceWindow.Command.WORK -> select("Work")
            BackgroundVoiceWindow.Command.PAUSE -> playback(PlaybackControl.PAUSE)
            BackgroundVoiceWindow.Command.RESUME -> playback(PlaybackControl.RESUME)
        }
    }

    private fun playback(control: PlaybackControl) {
        if (session.allActionsPreauthorized) session.controlPlayback(control, ::canListen)
        else speak("Pause and Resume require session approval for native actions. Open Permissions to allow them, or use the player's controls.")
    }

    private fun select(mode: String) {
        session.selectMode(mode)
        speak("${session.mode} selected.")
    }

    private fun stopCapture() {
        capture?.stop()
        capture = null
    }

    private fun stopSpeech() {
        speechTicket++
        speaking = false
        tts?.stop()
    }

    private fun speak(text: String) {
        if (!canListen()) return
        stopSpeech()
        stopCapture()
        speaking = true
        val ticket = speechTicket
        val id = "background-voice-$ticket"
        fun done() { if (ticket == speechTicket) stopSpeech() }
        fun play() {
            if (ticket != speechTicket || !canListen()) { done(); return }
            val engine = tts ?: run { done(); return }
            val available = engine.voices.orEmpty().filter { !it.isNetworkConnectionRequired }
            val voice = available.firstOrNull { it.locale.language == Locale.getDefault().language }
                ?: available.firstOrNull { it.locale.language == "en" }
            if (voice == null || engine.setVoice(voice) != TextToSpeech.SUCCESS) {
                done()
                show("Offline speech playback unavailable · open the panel for results")
                return
            }
            engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) = Unit
                override fun onDone(utteranceId: String?) { if (utteranceId == id) ui.post { done() } }
                @Deprecated("Required by Android") override fun onError(utteranceId: String?) { onDone(utteranceId) }
            })
            if (engine.speak(text.take(3800), TextToSpeech.QUEUE_FLUSH, null, id) != TextToSpeech.SUCCESS) done()
        }
        if (ttsReady) play()
        else {
            tts?.shutdown()
            tts = TextToSpeech(applicationContext) { code ->
                ui.post {
                    if (ticket == speechTicket && speaking) {
                        ttsReady = code == TextToSpeech.SUCCESS
                        if (ttsReady) play() else {
                            done()
                            show("Offline speech playback unavailable · open the panel for results")
                        }
                    }
                }
            }
        }
        ui.postDelayed({ done() }, 45_000)
    }

    private fun notifications() = getSystemService(NotificationManager::class.java)
    private fun notification(detail: String): Notification {
        val panel = PendingIntent.getActivity(this, 1,
            Intent(this, PanelActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(this, 2, Intent(this, BackgroundVoiceService::class.java).setAction(STOP), PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle("Quest Assistant voice")
            .setContentText(detail)
            .setContentIntent(panel)
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .addAction(Notification.Action.Builder(null, "Stop voice and current task", stop).build())
            .build()
    }

    private fun show(detail: String) {
        if (!foreground || detail == notificationState) return
        notificationState = detail
        if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) {
            notifications().notify(NOTIFICATION, notification(detail))
        }
    }

    private fun releaseAudio() {
        stopCapture()
        if (speaking) stopSpeech()
    }

    private fun finish(detail: String? = null) {
        if (grant == activeGrant) activeGrant = 0L
        releaseAudio()
        foreground = false
        ui.removeCallbacksAndMessages(null)
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
        if (detail != null) session.report(detail)
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        finish("Background voice ended with the assistant task.")
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        if (running === this) running = null
        if (grant == activeGrant) activeGrant = 0L
        foreground = false
        releaseAudio()
        ui.removeCallbacksAndMessages(null)
        if (receiverRegistered) unregisterReceiver(screen)
        tts?.shutdown()
        super.onDestroy()
    }
}
