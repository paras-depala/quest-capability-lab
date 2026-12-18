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

/** Explicit session. The panel and background service share one microphone. */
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
        private var panelGone=false
        // Both focused surfaces use VoiceNavigation. This service runs turns
        // only after the foreground listener has released the microphone.
        internal fun panelResumed(){panelGone=false}
        internal fun releaseSpeechMute():Boolean{
            val mute=running?.speechMute?:return true
            mute.release()
            return !mute.active
        }
        internal fun panelRemoved():Boolean{
            if(!enabled())return false
            panelGone=true
            running?.trace("panel_removed")
            return true
        }

        internal fun enabled() = activeGrant != 0L
        internal fun adSession():Long {
            val service=running?:return 0L
            if(!service.foreground||!service.permitted()||!service.window.awake(SystemClock.elapsedRealtime()))return 0L
            return activeGrant
        }

        // The 2D panel can remain visible beside a player even after onPause.
        // Keep it in sync with the service without reopening the recorder.
        private val observers=mutableSetOf<()->Unit>()
        internal fun observePanel(update:()->Unit){observers.add(update);update()}
        internal fun forgetPanel(update:()->Unit){observers.remove(update)}
        private fun refreshPanels(){observers.toList().forEach{it()}}
        internal fun panelDetail()=running?.takeIf{it.foreground&&it.grant==activeGrant}?.notificationState

        internal fun enable(activity: Activity, focused: () -> Boolean) {
            if (enabled() || !focused() || activity.isFinishing || activity.isDestroyed ||
                !AssistantSession.backgroundAllowed || !AssistantSession.voiceModeActive || !AssistantSession.microphoneAllowed ||
                activity.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED
            ) return
            activeGrant = ++nextGrant
            val component = try {
                activity.startForegroundService(Intent(activity, BackgroundVoiceService::class.java)
                    .setAction(START).putExtra(GRANT, activeGrant))
            } catch (_: RuntimeException) { null }
            if (component == null) {
                activeGrant = 0L
                AssistantSession.report("Android declined background voice. Voice Mode is available while Rosie is open.")
            }
        }

        internal fun disable(context: Context) {
            if (!enabled() && running == null) return
            activeGrant = 0L
            running?.releaseAudio()
            refreshPanels()
            context.stopService(Intent(context, BackgroundVoiceService::class.java))
        }

        internal fun runCheckTurn(text:String):Boolean{
            val service=running?:return false
            if(!service.canListen()||AssistantSession.busy||
                !AssistantSession.mediaPreauthorized)return false
            // A validated synthetic follow-up interrupts the previous spoken receipt
            // just as an accepted barge-in does. Do not combine this with mic evidence.
            if(service.speaking)service.stopSpeech()
            service.observedReply=AssistantSession.replySerial
            service.stopCapture()
            service.trace("synthetic_turn")
            val control=MediaConversation.control(text)
            if(control!=null){
                val target=MediaNavigation.playbackTarget()?.takeIf{it.app==MediaApp.YOUTUBE}?:return false
                service.runPlaybackAction(control,target)
                return true
            }
            val step=MediaConversation.parse(text)
            val request=MediaRules.parse(text)
            if(step==null&&request?.episode!=EpisodeSelection.Next)return false
            service.route(text,true,synthetic=true)
            return true
        }

        internal fun yieldAudio() { running?.yieldToPanel() }
        internal fun checkHandoff() { running?.scheduleNow() }
    }

    private val session = AssistantSession
    private val ui = Handler(Looper.getMainLooper())
    private lateinit var window: BackgroundVoiceWindow
    private var grant = 0L
    private var capture: QuietSpeechCapture? = null
    private var captureForInterrupt = false
    private var mediaAtCapture = false
    private var captureSpeech = false
    private var failures = 0
    private var lastSpoken = ""
    private var echoUntil = 0L
    private var held = false
    private var lastId=0L
    private var heardAt=0L
    private var dispatchedAt=0L
    private var routedOp=-1L
    private var micReady=false
    private var decoding=0
    private var gapStart=0L
    private val mediaWindow=PlaybackAudioWindow()
    private val speechMute by lazy { androidSpeechMute(this){trace("speech_mute="+it)} }
    private fun silencePlayback(active:Boolean) {
        if(!active){speechMute.release();return}
        if(!session.mediaAllowed||!canListen()||session.busy||speaking||!window.awake(SystemClock.elapsedRealtime())||
            !mediaPlaying())return
        speechMute.begin(SystemClock.elapsedRealtime(),MediaNavigation.playbackTarget())
    }
    private var focus:android.media.AudioFocusRequest?=null
    private var focusDisabled=false
    private var nextFocus=0L
    private fun releaseFocus(){
        val request=focus?:return
        focus=null
        runCatching{getSystemService(android.media.AudioManager::class.java).abandonAudioFocusRequest(request)}
        trace("focus_released")
    }
    private fun duck(){
        val now=SystemClock.elapsedRealtime()
        if(!session.mediaAllowed||focusDisabled||focus!=null||now<nextFocus||!canListen()||!mediaPlaying()||
            MediaNavigation.playbackTarget()==null)return
        val audio=getSystemService(android.media.AudioManager::class.java)
        val attrs=android.media.AudioAttributes.Builder().setUsage(android.media.AudioAttributes.USAGE_ASSISTANT)
            .setContentType(android.media.AudioAttributes.CONTENT_TYPE_SPEECH).build()
        lateinit var request:android.media.AudioFocusRequest
        request=android.media.AudioFocusRequest.Builder(android.media.AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
            .setAudioAttributes(attrs).setOnAudioFocusChangeListener({change->
                if(focus===request&&change<0){focusDisabled=true;releaseFocus()}
            },ui).build()
        nextFocus=now+8000L
        if(runCatching{audio.requestAudioFocus(request)}.getOrNull()!=android.media.AudioManager.AUDIOFOCUS_REQUEST_GRANTED){
            focusDisabled=true
            trace("focus_denied")
            return
        }
        trace("focus_granted")
        focus=request
        ui.postDelayed({
            if(focus===request&&!mediaPlaying()){focusDisabled=true;trace("focus_interrupted");releaseFocus()}
        },300L)
        ui.postDelayed({if(focus===request)releaseFocus()},3500L)
    }
    private fun mediaPlaying()=ContinuousVoice.playing(this)
    private fun trace(event:String)=android.util.Log.i("QuestContinuous",event)
    private var nextCapture = 0L
    private var observedReply = 0L
    private val speech by lazy { OfflineSpeech(this) }
    private var speechTicket = 0L
    private var speaking = false
    private var explicitRead = false
    private var notificationState = ""
    private var foreground = false
    private var receiverRegistered = false
    private val screen = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when(intent.action){
                Intent.ACTION_SCREEN_OFF -> pauseForScreen()
                Intent.ACTION_SCREEN_ON -> scheduleNow()
            }
        }
    }
    private fun scheduleNow(){
        ui.removeCallbacks(tick)
        if(foreground)ui.post(tick)
    }
    private fun pauseForScreen(){
        ui.removeCallbacks(tick)
        releaseAudio()
        show("Screen off · microphone paused")
    }
    private val tick = object : Runnable {
        override fun run() {
            val now = SystemClock.elapsedRealtime()
            when {
                !permitted() -> finish("Background voice permission ended.")
                window.expired(now) -> finish("Background voice session expired. Re-enable it in Permissions.")
                !getSystemService(PowerManager::class.java).isInteractive -> {
                    pauseForScreen()
                    return // SCREEN_ON rechecks the existing grant. Never start a new session.
                }
                else -> {
                    if(session.autoSkipAds&&session.mediaPreauthorized&&window.awake(now))
                        MediaNavigation.mediaPulse(grant,now,::mediaPlaying)
                    if(VoiceNavigation.reservesMicrophone()){
                        yieldToPanel()
                        // Focus and lifecycle events post immediately. Keep a slow
                        // fallback for system windows that disappear without callbacks.
                        if(foreground)ui.postDelayed(this,1000L)
                        return
                    }
                    if(VisionCapture.capturing()||session.mediaSettingsOpen)yieldToPanel()
                    else listenInBackground(now)
                }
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
            session.setVoiceMode(false)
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
            window = BackgroundVoiceWindow(SystemClock.elapsedRealtime(),continuous=true)
            trace("session_started")
            observedReply = session.replySerial
            if (!receiverRegistered) {
                registerReceiver(screen, IntentFilter(Intent.ACTION_SCREEN_OFF).apply {
                    addAction(Intent.ACTION_SCREEN_ON)
                }, RECEIVER_NOT_EXPORTED)
                receiverRegistered = true
            }
            ui.removeCallbacks(tick)
            ui.post(tick)
        } catch (_: RuntimeException) {
            finish("Android declined background voice. Voice Mode is available while Rosie is open.")
        }
        return START_NOT_STICKY
    }

    private fun permitted() = grant != 0L && grant == activeGrant && session.policy != null && session.voiceModeActive &&
        session.backgroundAllowed && session.microphoneAllowed && checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    private fun canListen() = foreground && permitted() && !window.expired(SystemClock.elapsedRealtime()) &&
        getSystemService(PowerManager::class.java).isInteractive && !VoiceNavigation.reservesMicrophone() &&
        !VisionCapture.capturing() && !session.mediaSettingsOpen

    private fun yieldToPanel() {
        if(capture!=null||speaking||held||focus!=null||speechMute.active)releaseAudio()
        observedReply=session.replySerial
        show(VoiceIndicator.PANEL_OWNER)
    }

    private fun listenInBackground(now: Long) {
        if (speaking && !explicitRead && !session.shouldSpeakReplies) stopSpeech()
        if(routedOp>=0&&(!session.busy||session.operationToken()!=routedOp)){
            trace("completed id="+lastId+" action_ms="+(now-dispatchedAt)+" total_ms="+(now-heardAt)+
                " outcome="+if(session.operationToken()!=routedOp)"superseded" else session.checkEvidence.name)
            routedOp=-1L
        }
        if (session.replySerial != observedReply) {
            observedReply = session.replySerial
            if (session.shouldSpeakReplies && session.claimSpokenReply(observedReply)) speak(session.spokenReply)
        }
        // Open the echo-controlled input immediately on Resume so the next
        // utterance can start while Android is still verifying the player.
        val resuming=session.resuming(now)&&!speaking
        val interruptOnly = session.busy&&!resuming
        // A buffering gap must not tear down the decoder mid-request. Keep
        // the stricter media filter until the player changes or Pause verifies.
        if(speechMute.active)speechMute.check(now,MediaNavigation.playbackTarget(),
            !session.busy&&!speaking&&window.awake(now))
        // Muting can make Android report no music. Keep the original mic, echo
        // cancellation and player binding until the speaker finishes.
        val nearby = !speaking && (mediaWindow.nearby(now,resuming||speechMute.active||mediaPlaying(),
            {session.pausedTarget(now)}, {MediaNavigation.playbackTarget()})||focus!=null)
        if (captureForInterrupt != interruptOnly || captureSpeech!=speaking ||
            mediaAtCapture!=nearby && !interruptOnly) stopCapture()
        if (capture == null && now >= nextCapture) {
            captureForInterrupt = interruptOnly
            mediaAtCapture=nearby
            captureSpeech=speaking
            val barge=speaking&&!interruptOnly
            val continuous=!speaking&&!interruptOnly
            val paused=if(continuous&&!nearby)session.pausedTarget(now) else null
            val epoch=session.nativePermissionEpoch
            val op=session.operationToken()
            val thread=session.activeThreadId()
            val players=if((continuous||barge)&&session.mediaPreauthorized)
                ContinuousVoice.TurnPlayers(MediaNavigation.voiceTarget()) else null
            capture = QuietSpeechCapture(applicationContext,
                ready = {
                    if (canListen()) {
                        HeadsetAcceptance.note(HeadsetAcceptance.Signal.BACKGROUND_MIC)
                        micReady=true
                        if(gapStart>0L)trace("mic_gap_ms="+(SystemClock.elapsedRealtime()-gapStart))
                        gapStart=0L
                        failures=0
                        trace("ready media="+nearby+" interrupt="+interruptOnly+" speaking="+speaking+" paused="+(paused!=null))
                        showListening()
                    }
                },
                result = { value ->
                    // Keep the original reply paused through echo, scope and media
                    // checks. Resuming here would make our own track look like media.
                    val cut=barge && held && speaking
                    val pausedTicket=speechTicket
                    if(!continuous){stopCapture(keepPaused=cut);nextCapture = SystemClock.elapsedRealtime() + 120}
                    val abort=AbortWords.recognized(value)!=null
                    if (canListen() && (abort ||
                        epoch==session.nativePermissionEpoch&&op==session.operationToken()&&thread==session.activeThreadId())){
                        val armedTarget=players?.target
                        val current=if(players!=null&&!abort&&value!=null)MediaNavigation.voiceTarget() else null
                        val echo=value!=null&&(speaking||SystemClock.elapsedRealtime()<echoUntil)&&VoiceTurnRouter.echo(value.text,lastSpoken)
                        val local=if(armedTarget?.packageName=="com.stremio.twod")ContinuousVoice.localPlayer(value) else null
                        val browse=if(players!=null&&value!=null&&RoutineControls.clear(value,true)&&current==armedTarget)
                            session.browseChoice(value.text,current) else null
                        if(abort)acceptTurn(value,interruptOnly)
                        else if(players?.stale(value,current){session.playerAnswer(it)!=null}==true){
                            trace("ignored kind=stale_owner")
                        }
                        else if(browse!=null){
                            if(!echo&&!session.busy&&!interruptOnly&&(!barge||cut)&&
                                window.awake(SystemClock.elapsedRealtime())&&session.mediaPreauthorized&&
                                MediaNavigation.voiceTarget()==current){
                                if(barge)stopSpeech()
                                ContinuousChecks.stop()
                                session.runPlayerWindow(browse,current,requireNotNull(value).text,::canListen)
                            }
                        }
                        else if(local!=null&&value!=null){
                            val text=ContinuousVoice.clean(value.text)
                            val time=SystemClock.elapsedRealtime()
                            if(echo)trace("ignored kind=echo")
                            else if(!session.mediaPreauthorized||!window.awake(time)||(if(barge)!cut else speaking)||
                                !ContinuousVoice.localScope(armedTarget,current,session.playerAnswer(text))){
                                trace("ignored kind=track_scope")
                            }else if(resuming&&session.busy&&local==MediaConversation.Control(PlaybackControl.PAUSE)){
                                trace("queued_opposite")
                                afterResume(requireNotNull(armedTarget),op,epoch,thread,time+4000L)
                            }else if(!session.busy){
                                if(barge)stopSpeech()
                                ContinuousChecks.stop()
                                trace("local_player")
                                session.followMedia(text,local,true,::canListen)
                            }
                        }
                        else if(value?.recoveredTrack!=null&&(!session.mediaPreauthorized||
                            !ContinuousVoice.recoveryInScope(value,armedTarget,current,
                                session.playerAnswer(ContinuousVoice.clean(value.text))))){
                            trace("ignored kind=track_scope")
                        }
                        else if(!echo&&resuming&&session.busy&&value?.usableForControl()==true&&
                            value.noSpeech<=.35f&&MediaConversation.control(value.text)==PlaybackControl.PAUSE){
                            current?.let{
                                trace("queued_opposite")
                                afterResume(it,op,epoch,thread,SystemClock.elapsedRealtime()+4000L)
                            }
                        }
                        else if(!echo&&paused!=null&&ContinuousVoice.resumeWords(value)){
                            val time=SystemClock.elapsedRealtime()
                            if(ContinuousVoice.resumeMatch(value)&&!session.busy&&window.awake(time)&&!mediaPlaying()&&
                                session.pausedTarget(time)==paused&&current!=null&&MediaNavigation.parentPlayer(current)==paused){
                                trace("command=RESUME")
                                ContinuousChecks.stop()
                                stopCapture()
                                runPlaybackAction(PlaybackControl.RESUME,current)
                            }else trace("ignored media=false kind=resume_scope")
                        }else if(!echo&&(!barge||cut&&(value?.usableForControl()==true||
                            RoutineControls.retain(value,true)||
                            QuestControl.spoken(value,media=true)!=null||QuestControl.settingsPrompt(value,media=true)))){
                            acceptTurn(value,interruptOnly,if(cut)mediaPlaying() else null)
                        }else trace(if(echo)"ignored kind=echo" else "ignored kind=barge_gate")
                    }else trace("ignored kind=stale_owner")
                    // A rejected interruption resumes only its own track. Accepted
                    // turns stop it and advance the ticket before starting new work.
                    if(cut && speaking && speechTicket==pausedTicket)speech.hold(false)
                    if(continuous&&session.operationToken()!=op&&session.busy){
                        routedOp=session.operationToken()
                        dispatchedAt=SystemClock.elapsedRealtime()
                        trace("routed id="+lastId+" elapsed_ms="+(dispatchedAt-heardAt))
                    }
                    if(continuous&&(session.busy&&!resuming||session.operationToken()!=op||session.nativePermissionEpoch!=epoch||
                        session.activeThreadId()!=thread||speaking||!canListen()))stopCapture()
                },
                failure = {
                    stopCapture()
                    if(foreground){
                        failures=(failures+1).coerceAtMost(5)
                        nextCapture=SystemClock.elapsedRealtime()+failures*1500L
                        show(it)
                        trace("mic_unavailable")
                    }
                },
                interruptOnly = interruptOnly,
                playback = speaking,
                backgroundCommands = false,
                mediaNearby=nearby,continuous=continuous,pausedPlayer=paused!=null,
                stremioPicker=players?.target?.packageName=="com.stremio.twod",
                youtubePicker=PlayerWindowRequest.youtube(players?.target),
                onUtterance={if(players!=null&&canListen()&&session.mediaPreauthorized)
                    players.beginTurn(MediaNavigation.voiceTarget())},
                queuedTurn={id->
                    if(continuous&&canListen()&&session.mediaPreauthorized&&players!=null){
                        val current=MediaNavigation.voiceTarget()
                        if(!PlayerWindowRequest.youtube(players.target)||players.target==current)players.queue(id,current)
                    }
                },
                onTurn={id,end->
                    lastId=id;heardAt=end
                    players?.select(id)
                    if(!session.busy&&!ContinuousChecks.active())session.resetCheckEvidence()
                },
                onDecode={start->decoding=(decoding+if(start)1 else -1).coerceAtLeast(0)},
                onSpeech=if(nearby&&continuous) ::silencePlayback else null,
                onHold=if(barge)({value-> if(speaking){held=value;speech.hold(value)}}) else null
            ).also { it.start() }
        }
        if (speaking) show("Speaking · say Stop everything")
        else if (session.busy) show("Task running · say Stop everything")
        else if(decoding>0)show("Transcribing locally")
        else if(micReady)showListening()
        else if(!micReady&&now>=nextCapture)show(VoiceIndicator.OPENING)
    }

    // Resume owns the current operation until Android confirms it. An immediate
    // explicit Pause may wait for that receipt but cannot follow a different task.
    private fun afterResume(target:PlaybackTarget,op:Long,epoch:Long,thread:String,until:Long){
        val now=SystemClock.elapsedRealtime()
        if(!canListen()||now>=until||session.operationToken()!=op||session.nativePermissionEpoch!=epoch||
            session.activeThreadId()!=thread||!session.mediaPreauthorized||!window.awake(now)){
            trace("ignored kind=opposite_expired")
            return
        }
        if(session.busy){
            ui.postDelayed({afterResume(target,op,epoch,thread,until)},100L)
            return
        }
        if(session.checkEvidence==MediaEvidence.RESUMED&&MediaNavigation.playbackTarget()==target){
            ContinuousChecks.stop()
            stopCapture()
            runPlaybackAction(PlaybackControl.PAUSE,target)
        }else trace("ignored kind=resume_unverified")
    }

    private fun acceptTurn(value: QuietTranscript?, interruptOnly: Boolean,
                           mediaWhileHeld: Boolean? = null) {
        val now = SystemClock.elapsedRealtime()
        val interrupt = window.accept(value, now, true)
        if (interrupt != null) {
            handle(interrupt)
            return
        }
        val busy=session.busy||(speaking&&mediaWhileHeld==null)||interruptOnly
        val headset=value!=null&&QuestCommand.parse(value.text)!=null
        val command=if(headset)null else window.accept(value,now,busy)
        if(command!=null){
            if(mediaWhileHeld!=null)stopSpeech()
            trace("command="+command.name)
            handle(command)
        }else if(!busy&&window.awake(now)&&value!=null){
            val nearby=mediaWhileHeld ?: (mediaAtCapture||mediaPlaying())
            val follow=session.playerAnswer(value.text)!=null||session.awaitingPlaybackDetail(value.text)
            val rejection=ContinuousVoice.rejection(value,nearby,follow,if(now<echoUntil)lastSpoken else "",
                    session.mediaPreauthorized&&MediaRules.normalized(value.text)=="subtitles"&&MediaNavigation.playbackTarget()?.packageName=="com.stremio.twod")
            if(rejection==null){
                if(mediaWhileHeld!=null)stopSpeech()
                SpeechMode.command(value.text)?.let{ request ->
                    if(request.verb=="read"){
                        if(session.lastReply.isNotBlank())speak(session.lastReply,explicit=true)
                        else session.reportLocalReply("There’s no reply to read yet.")
                    }else session.setSpeechMode(SpeechMode.valueOf(request.target))
                    return
                }
                val local=QuestControl.spoken(value,nearby)
                if(local!=null){
                    ContinuousChecks.stop()
                    trace("headset_command kind="+(if(local is QuestCommand.Open)local.name else local.javaClass.simpleName))
                    session.runQuestCommand(local,scope=::canListen)
                }else if(!headset)route(ContinuousVoice.clean(value.text),value.usableForControl(),
                    explicitMedia=RoutineControls.retain(value,nearby))
            }else trace("ignored media="+nearby+" kind="+ContinuousVoice.kind(value)+" reason="+rejection.name)
        }
    }

    private fun route(text:String,confident:Boolean,synthetic:Boolean=false,explicitMedia:Boolean=false){
        if(text.isBlank()||!canListen()||session.busy)return
        if(!synthetic)ContinuousChecks.stop()
        // The typed local path above owns headset commands. Synthetic media
        // jobs and conversational fallback may never promote one.
        if(QuestCommand.parse(text)!=null)return
        PlayerWindowRequest.parse(text)?.let { command ->
            if(synthetic||!explicitMedia)return
            trace("local_window="+command.javaClass.simpleName)
            session.runPlayerWindow(command,utterance=text) { permitted() && window.awake(SystemClock.elapsedRealtime()) &&
                !VisionCapture.capturing() && !session.mediaSettingsOpen }
            return
        }
        MediaLaunch.parse(text)?.let { launch ->
            if(synthetic||!explicitMedia)return
            if(session.appsPreauthorized){
                val action=InstalledApps(this).openMedia(launch)
                session.reportActionReply(action.detail,routine=action.successful)
            }
            else session.reportLocalReply("App access is off in Permissions.")
            return
        }
        val settings=QuestSettingsTool.pages(text).isNotEmpty()
        val step=if(settings)null else session.playerAnswer(text)?:MediaConversation.parse(text)
        val request=if(settings)null else session.movieChoice(text)?:MediaRules.parse(text)
        if(synthetic&&step is MediaConversation.Resize)return
        if(step!=null||request!=null){
            if(!confident&&!MediaConversation.searchOnly(text)||request?.confirmAppName==true){session.reportLocalReply("Say that again?");return}
            if(if(step!=null) !session.canFollow(step) else !session.mediaPreauthorized){
                session.reportLocalReply("Check permission for this action in the Assistant panel.");return
            }
            trace("media="+(step?.javaClass?.simpleName?:request?.app?.name))
            if(step!=null)session.followMedia(text,step,!synthetic,::canListen)
            else session.backgroundMedia(text,requireNotNull(request),::canListen,!synthetic)
            return
        }
        if(synthetic)return
        val executor=if((confident||settings)&&session.appsPreauthorized)BackgroundActions(this,text,::canListen) else null
        trace("chat tools="+(executor!=null))
        if(!session.send(text,executor,spokenRequest=true))session.reportLocalReply("Check the chat connection.")
    }

    private fun showListening() {
        show(if (window.awake(SystemClock.elapsedRealtime())) VoiceIndicator.READY
            else "Microphone listening · say Hey Assistant")
    }

    private fun handle(command: BackgroundVoiceWindow.Command) {
        ContinuousChecks.stop()
        when (command) {
            BackgroundVoiceWindow.Command.WAKE -> {
                HeadsetAcceptance.note(HeadsetAcceptance.Signal.WAKE)
                speak("I'm listening.")
            }
            BackgroundVoiceWindow.Command.SLEEP -> {
                HeadsetAcceptance.note(HeadsetAcceptance.Signal.SLEEP)
                speak("Sleeping. Say Hey Assistant to wake me.")
            }
            BackgroundVoiceWindow.Command.STOP -> {
                HeadsetAcceptance.note(HeadsetAcceptance.Signal.STOP)
                stopSpeech()
                val prior = session.replySerial
                session.cancel(stopReplyOnly=true)
                session.setMotion("Stationary")
                val result = if (session.shouldSpeakReplies && session.replySerial != prior && session.claimSpokenReply(session.replySerial)) {
                    observedReply = session.replySerial
                    session.spokenReply
                } else "Stopped."
                speak(result)
            }
            BackgroundVoiceWindow.Command.OFF -> {
                trace("voice_off")
                session.cancel()
                session.setVoiceMode(false)
                finish("Background voice stopped. Open the panel to enable it again.")
                HeadsetAcceptance.note(HeadsetAcceptance.Signal.MIC_OFF)
            }
            BackgroundVoiceWindow.Command.STATUS -> {
                HeadsetAcceptance.note(HeadsetAcceptance.Signal.STATUS)
                session.reportLocalReply(if(session.nativeToolsAllowed)QuestStatus.read(this,QuestCommand.Info.BATTERY) else "Device tools are off.")
            }
            BackgroundVoiceWindow.Command.CHAT -> select("Chat")
            BackgroundVoiceWindow.Command.WORK -> select("Work")
            BackgroundVoiceWindow.Command.PAUSE -> playback(PlaybackControl.PAUSE)
            BackgroundVoiceWindow.Command.RESUME -> playback(PlaybackControl.RESUME)
            BackgroundVoiceWindow.Command.NEXT_EPISODE -> playback(null)
        }
    }

    private fun playback(control: PlaybackControl?) {
        if (!session.mediaPreauthorized || !MediaNavigation.available()) {
            session.reportLocalReply("Enable playback controls.")
            return
        }
        val target = if(control!=null)MediaNavigation.voiceTarget() else MediaNavigation.playbackTarget()
        if (target == null || control == null && target.app != MediaApp.STREMIO) {
            session.reportLocalReply(if (control == null) "Focus Stremio to play the next episode."
                else "Focus the player.")
            return
        }
        runPlaybackAction(control, target)
    }

    private fun runPlaybackAction(control: PlaybackControl?, target: PlaybackTarget) {
        if (!canListen() || session.busy || !session.mediaPreauthorized) return
        if (control == null) session.startStremioNext(target, ::canListen)
        else session.controlPlayback(control, target, ::canListen)
    }

    private fun select(mode: String) {
        session.selectMode(mode)
        session.reportLocalReply("${session.mode} selected.")
    }

    private fun stopCapture(keepPaused: Boolean = false) {
        speechMute.release()
        if(held){held=false;if(!keepPaused)speech.hold(false)}
        if(!speaking)releaseFocus()
        if(micReady)gapStart=SystemClock.elapsedRealtime()
        micReady=false
        decoding=0
        capture?.stop()
        capture = null
    }

    private fun stopSpeech() {
        releaseFocus()
        speechTicket++
        if(speaking)echoUntil=SystemClock.elapsedRealtime()+1800L
        speaking = false
        explicitRead = false
        held = false
        speech.stop()
    }

    private fun speak(text: String,explicit:Boolean=false) {
        if (!canListen() || !explicit && !session.shouldSpeakReplies) return
        stopSpeech()
        stopCapture()
        speaking = true
        explicitRead = explicit
        lastSpoken=text
        duck()
        trace("speaking")
        val ticket = speechTicket
        speech.say(text.take(3800)) { ok ->
            if (ticket == speechTicket) {
                stopSpeech()
                if (!ok) show("Offline speech playback unavailable · open the panel for results")
            }
        }
        ui.postDelayed({ if (ticket == speechTicket) stopSpeech() }, 45_000)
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
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .addAction(Notification.Action.Builder(null, "Stop voice and current task", stop).build())
            .build()
    }

    private fun show(detail: String) {
        if (!foreground || detail == notificationState) return
        notificationState = detail
        refreshPanels()
        if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) {
            notifications().notify(NOTIFICATION, notification(detail))
        }
    }

    private fun releaseAudio() {
        mediaWindow.clear()
        stopCapture()
        if (speaking) stopSpeech()
        // Teardown removes the periodic checks. Finish any bounded release retries here.
        repeat(2) { if(speechMute.active)speechMute.release() }
    }

    private fun finish(detail: String? = null) {
        if (grant == activeGrant) activeGrant = 0L
        releaseAudio()
        foreground = false
        refreshPanels()
        ui.removeCallbacksAndMessages(null)
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
        if (detail != null) session.report(detail)
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        // A dismissed panel is not a Stop command. No new service or grant is
        // created here. Force-stop, mic revocation and notification Stop still end it.
        if(foreground&&permitted())trace("task_removed")
        else finish("Background voice ended with the assistant task.")
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        if (running === this) running = null
        if (grant == activeGrant) activeGrant = 0L
        if(panelGone&&!enabled()){
            panelGone=false
            session.endOperationalSession()
        }
        foreground = false
        refreshPanels()
        releaseAudio()
        ui.removeCallbacksAndMessages(null)
        if (receiverRegistered) unregisterReceiver(screen)
        speech.shutdown()
        super.onDestroy()
    }
}
