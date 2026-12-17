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
        // Installed only while the immersive scene has XR focus. The same
        // continuous microphone keeps handling chat, media and interruption.
        private var roomControl:((UiSpeech)->Boolean)?=null
        private var roomHeard:((String)->Unit)?=null
        private var roomContext: String? = null
        private var roomMedia: (() -> Boolean)? = null

        // Keep the service as owner, but retire audio from an earlier XR interval,
        // persona or thread. A queued utterance cannot cross into the new room.
        internal fun bindRoom(control:(UiSpeech)->Boolean, heard:(String)->Unit, playing:()->Boolean, context:String?) {
            if(context==null && roomControl!==control)return
            if(roomControl===control && roomContext==context)return
            roomControl=control.takeIf { context!=null }
            roomHeard=heard.takeIf { context!=null }
            roomMedia=playing.takeIf { context!=null }
            roomContext=context
            running?.mediaWindow?.clear()
            running?.stopCapture()
        }

        internal fun playbackFrame()=running?.takeIf { it.speaking }?.speech?.playbackFrame()
        internal fun repeatInRoom(text:String){running?.takeIf { it.canListen() }?.speak(text)}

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

        // The 2D panel can remain visible beside a player even after onPause.
        // Keep it in sync with the service without reopening the recorder.
        private val observers=mutableSetOf<()->Unit>()
        internal fun observePanel(update:()->Unit){observers.add(update);update()}
        internal fun forgetPanel(update:()->Unit){observers.remove(update)}
        private fun refreshPanels(){observers.toList().forEach{it()}}
        internal fun panelDetail()=running?.takeIf{it.foreground&&it.grant==activeGrant}?.notificationState

        internal fun enable(activity: Activity) {
            if (enabled() || !activity.hasWindowFocus() || activity.isFinishing ||
                !AssistantSession.backgroundAllowed || !AssistantSession.voiceModeActive || !AssistantSession.microphoneAllowed ||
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
            refreshPanels()
            context.stopService(Intent(context, BackgroundVoiceService::class.java))
        }

        internal fun runCheckTurn(text:String):Boolean{
            val service=running?:return false
            if(!service.canListen()||service.pendingApproval!=null||AssistantSession.busy||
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
                service.runPlaybackAction(control,target,false)
                return true
            }
            val step=MediaConversation.parse(text)
            val request=MediaRules.parse(text)
            if(step==null&&request?.episode!=EpisodeSelection.Next)return false
            service.route(text,true,synthetic=true)
            return true
        }

        internal fun yieldAudio() { running?.yieldToPanel() }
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
    private fun mediaPlaying()=roomMedia?.invoke() ?: ContinuousVoice.playing(this)
    private fun trace(event:String)=android.util.Log.i("QuestContinuous",event)
    private var captureApproval: PlaybackApproval? = null
    private var pendingApproval: PlaybackApproval? = null
    private var nextCapture = 0L
    private var observedReply = 0L
    private val speech by lazy { OfflineSpeech(this) }
    private var speechTicket = 0L
    private var speaking = false
    private var notificationState = ""
    private var foreground = false
    private var receiverRegistered = false
    private val screen = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == Intent.ACTION_SCREEN_OFF) pauseForScreen()
        }
    }
    private fun pauseForScreen(){
        releaseAudio()
        show("Screen off · microphone paused")
    }
    private val tick = object : Runnable {
        override fun run() {
            val now = SystemClock.elapsedRealtime()
            when {
                !permitted() -> finish("Background voice permission ended.")
                window.expired(now) -> finish("Background voice session expired. Re-enable it in Permissions.")
                !getSystemService(PowerManager::class.java).isInteractive -> pauseForScreen()
                VoiceNavigation.reservesMicrophone() || VisionCapture.capturing() || session.mediaSettingsOpen -> yieldToPanel()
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
        session.backgroundAllowed && session.microphoneAllowed && checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    private fun canListen() = foreground && permitted() && !window.expired(SystemClock.elapsedRealtime()) &&
        getSystemService(PowerManager::class.java).isInteractive && !VoiceNavigation.reservesMicrophone() &&
        !VisionCapture.capturing() && !session.mediaSettingsOpen

    private fun yieldToPanel() {
        releaseAudio()
        observedReply=session.replySerial
        show(VoiceIndicator.PANEL_OWNER)
    }

    private fun listenInBackground(now: Long) {
        if (speaking && !session.shouldSpeakReplies) stopSpeech()
        if(routedOp>=0&&(!session.busy||session.operationToken()!=routedOp)){
            trace("completed id="+lastId+" action_ms="+(now-dispatchedAt)+" total_ms="+(now-heardAt)+
                " outcome="+if(session.operationToken()!=routedOp)"superseded" else session.checkEvidence.name)
            routedOp=-1L
        }
        pendingApproval?.let { approval ->
            if (!validApproval(approval, now)) {
                pendingApproval = null
                speak("Playback approval ended. Ask again while the player is active.")
            }
        }
        if (session.replySerial != observedReply) {
            observedReply = session.replySerial
            if (session.shouldSpeakReplies && session.claimSpokenReply(observedReply)) speak(session.spokenReply)
        }
        val approval = pendingApproval?.takeIf { it.ready(now) && !speaking && !session.busy }
        // Open the echo-controlled input immediately on Resume so the next
        // utterance can start while Android is still verifying the player.
        val resuming=session.resuming(now)&&pendingApproval==null&&!speaking
        val interruptOnly = session.busy&&!resuming || pendingApproval != null && approval == null
        // A buffering gap must not tear down the decoder mid-request. Keep
        // the stricter media filter until the player changes or Pause verifies.
        if(speechMute.active)speechMute.check(now,MediaNavigation.playbackTarget(),
            !session.busy&&!speaking&&window.awake(now))
        // Muting can make Android report no music. Keep the original mic, echo
        // cancellation and player binding until the speaker finishes.
        val nearby = !speaking && (mediaWindow.nearby(now,resuming||speechMute.active||mediaPlaying(),
            {session.pausedTarget(now)}, {MediaNavigation.playbackTarget()})||focus!=null)
        if (captureForInterrupt != interruptOnly || captureApproval !== approval || captureSpeech!=speaking ||
            mediaAtCapture!=nearby && !interruptOnly) stopCapture()
        if (capture == null && now >= nextCapture) {
            captureForInterrupt = interruptOnly
            mediaAtCapture=nearby
            captureSpeech=speaking
            val barge=speaking&&!interruptOnly
            val continuous=!speaking&&!interruptOnly&&approval==null
            val paused=if(continuous&&!nearby)session.pausedTarget(now) else null
            val epoch=session.nativePermissionEpoch
            val op=session.operationToken()
            val thread=session.activeThreadId()
            val players=if((continuous||barge)&&session.mediaPreauthorized)
                ContinuousVoice.TurnPlayers(MediaNavigation.playbackTarget()) else null
            captureApproval = approval
            capture = QuietSpeechCapture(applicationContext,
                ready = {
                    if (canListen()) {
                        HeadsetAcceptance.note(HeadsetAcceptance.Signal.BACKGROUND_MIC)
                        micReady=true
                        if(gapStart>0L)trace("mic_gap_ms="+(SystemClock.elapsedRealtime()-gapStart))
                        gapStart=0L
                        failures=0
                        trace("ready media="+nearby+" interrupt="+interruptOnly+" speaking="+speaking+" paused="+(paused!=null))
                        if (approval == null) showListening()
                        else {
                            show("Listening for Approve or Deny")
                            HeadsetAcceptance.note(HeadsetAcceptance.Signal.APPROVAL_ARMED)
                        }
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
                        val current=if(players!=null&&!abort&&value!=null)MediaNavigation.playbackTarget() else null
                        val echo=value!=null&&(speaking||SystemClock.elapsedRealtime()<echoUntil)&&VoiceTurnRouter.echo(value.text,lastSpoken)
                        val local=if(armedTarget?.packageName=="com.stremio.twod")ContinuousVoice.localPlayer(value) else null
                        if(abort)acceptTurn(value,approval,interruptOnly)
                        else if(players?.stale(value,current){session.playerAnswer(it)!=null}==true){
                            trace("ignored kind=stale_owner")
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
                                runPlaybackAction(PlaybackControl.RESUME,current,false)
                            }else trace("ignored media=false kind=resume_scope")
                        }else if(!echo&&(!barge||cut&&(value?.usableForControl()==true||
                            QuestControl.spoken(value,media=true)!=null||QuestControl.settingsPrompt(value,media=true)))){
                            acceptTurn(value,approval,interruptOnly,if(cut)mediaPlaying() else null)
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
                approval = approval != null,
                interruptOnly = interruptOnly,
                playback = speaking,
                backgroundCommands = false,
                mediaNearby=nearby,continuous=continuous,pausedPlayer=paused!=null,
                stremioPicker=players?.target?.packageName=="com.stremio.twod",
                queuedTurn={id->
                    if(continuous&&canListen()&&session.mediaPreauthorized)players?.queue(id,MediaNavigation.playbackTarget())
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
        else if(micReady&&pendingApproval==null)showListening()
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
            runPlaybackAction(PlaybackControl.PAUSE,target,false)
        }else trace("ignored kind=resume_unverified")
    }

    private fun acceptTurn(value: QuietTranscript?, approval: PlaybackApproval?, interruptOnly: Boolean,
                           mediaWhileHeld: Boolean? = null) {
        val now = SystemClock.elapsedRealtime()
        val interrupt = window.accept(value, now, true)
        if (interrupt != null) {
            handle(interrupt)
            return
        }
        if (approval != null && pendingApproval === approval && approval.ready(now) && validApproval(approval, now)) {
            when (ApprovalWords.local(value)) {
                VoiceDecision.APPROVE -> {
                    HeadsetAcceptance.note(HeadsetAcceptance.Signal.APPROVAL_GRANTED)
                    pendingApproval = null
                    runPlaybackAction(approval.control, approval.target, true)
                }
                VoiceDecision.DENY -> {
                    HeadsetAcceptance.note(HeadsetAcceptance.Signal.APPROVAL_DENIED)
                    pendingApproval = null
                    speak("Playback request denied.")
                }
                VoiceDecision.REPEAT -> askApproval(approval)
                else -> Unit
            }
        } else if (pendingApproval == null && approval == null) {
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
                    roomHeard?.invoke(value.text)
                    val local=QuestControl.spoken(value,nearby)
                    if(local!=null){
                        ContinuousChecks.stop()
                        trace("headset_command kind="+(if(local is QuestCommand.Open)local.name else local.javaClass.simpleName))
                        session.runQuestCommand(local,scope=::canListen)
                    }else if(!headset)route(ContinuousVoice.clean(value.text),value.usableForControl())
                }else trace("ignored media="+nearby+" kind="+ContinuousVoice.kind(value)+" reason="+rejection.name)
            }
        }
    }

    private fun route(text:String,confident:Boolean,synthetic:Boolean=false){
        if(text.isBlank()||!canListen()||session.busy)return
        if(!synthetic)ContinuousChecks.stop()
        // The typed local path above owns headset commands. Synthetic media
        // jobs and conversational fallback may never promote one.
        if(QuestCommand.parse(text)!=null)return
        if(!synthetic&&confident){
            val control=roomControl
            if(control!=null&&VoiceUiWords.natural(text,false)?.let(control)==true)return
        }
        val settings=QuestSettingsTool.pages(text).isNotEmpty()
        val step=if(settings)null else session.playerAnswer(text)?:MediaConversation.parse(text)
        val request=if(settings)null else session.movieChoice(text)?:MediaRules.parse(text)
        if(synthetic&&step is MediaConversation.Resize)return
        if(step!=null||request!=null){
            if(!confident&&!MediaConversation.searchOnly(text)||request?.confirmAppName==true){speak("Say that again?");return}
            if(if(step!=null) !session.canFollow(step) else !session.mediaPreauthorized){
                speak("Check permission for this action in the Assistant panel.");return
            }
            trace("media="+(step?.javaClass?.simpleName?:request?.app?.name))
            if(step!=null)session.followMedia(text,step,!synthetic,::canListen)
            else session.backgroundMedia(text,requireNotNull(request),::canListen,!synthetic)
            return
        }
        if(synthetic)return
        if(SubmissionPolicy.requiresApproval(session.policy,session.requireReview)){
            speak("Open the panel to approve sending a chat request.");return
        }
        val executor=if((confident||settings)&&session.appsPreauthorized)BackgroundActions(this,text,::canListen) else null
        trace("chat tools="+(executor!=null))
        if(!session.send(text,executor,spokenRequest=true))speak("Check the chat connection.")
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
                pendingApproval = null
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
                speak(if(session.nativeToolsAllowed)QuestStatus.read(this,QuestCommand.Info.BATTERY) else "Device tools are off.")
            }
            BackgroundVoiceWindow.Command.CHAT -> select("Chat")
            BackgroundVoiceWindow.Command.WORK -> select("Work")
            BackgroundVoiceWindow.Command.PAUSE -> playback(PlaybackControl.PAUSE)
            BackgroundVoiceWindow.Command.RESUME -> playback(PlaybackControl.RESUME)
            BackgroundVoiceWindow.Command.NEXT_EPISODE -> playback(null)
        }
    }

    private fun playback(control: PlaybackControl?) {
        if (!session.mediaAllowed || !session.nativeToolsAllowed || !session.installedAppsAllowed || !MediaNavigation.available()) {
            speak("Enable playback controls.")
            return
        }
        val target = MediaNavigation.playbackTarget()
        if (target == null || control == null && target.app != MediaApp.STREMIO) {
            speak(if (control == null) "Focus Stremio to play the next episode."
                else "Focus the player.")
            return
        }
        if (session.mediaPreauthorized) {
            runPlaybackAction(control, target, false)
        } else if (session.voiceApprovalAllowed) {
            val approval = PlaybackApproval(control, target, session.nativePermissionEpoch,
                session.operationToken(), SystemClock.elapsedRealtime())
            pendingApproval = approval
            askApproval(approval)
        } else speak("Enable spoken approvals in Permissions or use the player's controls.")
    }

    private fun runPlaybackAction(control: PlaybackControl?, target: PlaybackTarget, approved: Boolean) {
        if (control == null) session.startStremioNext(target, approved, ::canListen)
        else session.controlPlayback(control, target, approved, ::canListen)
    }

    private fun validApproval(approval: PlaybackApproval, now: Long) =
        canListen() && !session.busy && session.voiceApprovalAllowed && session.mediaAllowed && session.nativeToolsAllowed &&
            session.installedAppsAllowed && approval.valid(now, MediaNavigation.playbackTarget(),
                session.nativePermissionEpoch, session.operationToken())

    private fun askApproval(approval: PlaybackApproval) {
        approval.waitForPrompt()
        val action = approval.control?.let { it.title + " playback in " + approval.target.app.title }
            ?: "Play the next episode in Stremio"
        val prompt = action + "? Say I approve this action, or say Deny."
        speak(prompt) { spoken ->
            if (pendingApproval === approval) {
                if (spoken) approval.promptSpoken(SystemClock.elapsedRealtime())
                else pendingApproval = null
            }
        }
    }

    private fun select(mode: String) {
        if(roomControl?.invoke(UiSpeech("click",mode))!=true)session.selectMode(mode)
        speak("${session.mode} selected.")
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
        captureApproval = null
    }

    private fun stopSpeech() {
        releaseFocus()
        speechTicket++
        if(speaking)echoUntil=SystemClock.elapsedRealtime()+1800L
        speaking = false
        held = false
        speech.stop()
    }

    private fun speak(text: String, onComplete: (Boolean) -> Unit = {}) {
        if (!canListen() || !session.shouldSpeakReplies) {
            onComplete(false)
            return
        }
        stopSpeech()
        stopCapture()
        speaking = true
        lastSpoken=text
        duck()
        trace("speaking")
        val ticket = speechTicket
        val id = "background-voice-$ticket"
        fun done(spoken: Boolean) {
            if (ticket != speechTicket) return
            stopSpeech()
            onComplete(spoken)
        }
        speech.say(text.take(3800)) { ok ->
            if (ticket == speechTicket) {
                done(ok && canListen())
                if (!ok) show("Offline speech playback unavailable · open the panel for results")
            }
        }
        ui.postDelayed({ done(false) }, 45_000)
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
        refreshPanels()
        if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) {
            notifications().notify(NOTIFICATION, notification(detail))
        }
    }

    private fun releaseAudio() {
        mediaWindow.clear()
        pendingApproval = null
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
