package dev.quest.assistant

import android.graphics.Rect

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

/** Process-local rendezvous for media requests and authorized YouTube Skip checks.
 * No screenshots, arbitrary gestures or model input. */
internal object MediaNavigation{
    private var service:MediaNavigationService?=null
    fun attach(value:MediaNavigationService){
        service=value
        AssistantSession.mediaAccessibilityChanged()
    }
    fun detach(value:MediaNavigationService){
        if(service!==value)return
        service=null
        AssistantSession.mediaAccessibilityChanged()
    }
    fun available()=service!=null
    internal fun closeService()=service?.takeIf{it.canCloseMediaWindow()}
    fun start(request:MediaRequest,target:String,permitted:()->Boolean,status:(String)->Unit,
              complete:(MediaOutcome)->Unit):Boolean =
        service?.begin(request,target,permitted,status,complete)==true
    fun launchMedia(target:AppTarget):ActionResult = service?.launchMedia(target)
        ?:ActionResult("unavailable","Media navigation is not connected.")
    fun launchAcceptanceApp(probe:AcceptanceMediaChecks.Probe,target:AppTarget):ActionResult =
        service?.launchAcceptanceApp(probe,target)
            ?:ActionResult("unavailable","Media accessibility access ended before launch.")
    fun showAcceptanceResults(){service?.showAcceptanceResults()}
    fun discoverStremio(target:AppTarget,allowed:()->Boolean,finished:(String,String,Boolean)->Unit):Boolean =
        service?.beginStremioDiscovery(target,allowed,finished)==true
    fun leavePlayer(target:PlaybackTarget,allowed:()->Boolean)=service?.leavePlayer(target,allowed)==true
    fun checkedTitlePick()=service?.checkedTitlePick()
    fun youtubeList(target:PlaybackTarget,command:YouTubeListRequest,allowed:()->Boolean,done:(MediaOutcome)->Unit):Boolean =
        service?.beginYouTubeList(target,command,allowed,done)==true
    fun player(command:PlayerCommand,target:PlaybackTarget,permitted:()->Boolean,identity:PlayerIdentity?,
               paused:Boolean,prior:TrackSpec?,complete:(MediaOutcome)->Unit):Boolean=
        service?.beginPlayer(command,target,permitted,identity,paused,prior,complete)==true
    fun parentPlayer(target:PlaybackTarget)=if(target.packageName=="com.stremio.twod")
        target.copy(windowId=service?.playerWindow(target.windowId)?:target.windowId) else target
    fun playbackTarget():PlaybackTarget?=service?.activePlaybackTarget()
    fun voiceTarget():PlaybackTarget?=service?.voiceTarget()
    fun mediaPulse(grant:Long,now:Long,audible:()->Boolean){service?.mediaPulse(grant,now,audible)}
    fun focusedPanel()=service?.focusedPanel()
    // Android may restrict new activities from a background microphone service.
    fun openQuestPage(page:QuestCommand.Open):String?=service?.let{QuestShortcuts.open(it,page)}
    fun playback(control:PlaybackControl,target:PlaybackTarget,permitted:()->Boolean,complete:(MediaOutcome)->Unit):Boolean =
        service?.beginPlayback(control,target,permitted,complete)==true
    fun stop(reason:String="Media navigation stopped by you."){service?.cancelTask(reason)}
    fun stopByUser(){service?.cancelByUser()}
    fun markLaunchAccepted(){service?.markLaunchAccepted()}
    fun openStremioSeries(request:MediaRequest,target:AppTarget,series:StremioSeries,episode:StremioEpisode?,
                          check:StremioPlaybackCheck,choice:StremioBackground.Choice?):Boolean =
        service?.openStremioSeries(request,target,series,episode,check,choice)==true
    fun openStremioSearch(request:MediaRequest,target:AppTarget):Boolean =
        service?.openStremioSearch(request,target)==true
}

/** Android's OS-approved accessibility service. Only the selected native media
 * app's visible nodes are read for a bounded request or playback watch. */
class MediaNavigationService:AccessibilityService(){
    private enum class Stage{SEEK,SEARCH,ENTER,SUBMIT,RESULT,PLAYER,VERIFY,STREMIO_ORDER,STREMIO_EPISODE,STREMIO_PLAYER}
    private data class Task(
        val request:MediaRequest,val target:String,val permitted:()->Boolean,
        val status:(String)->Unit,val complete:(MediaOutcome)->Unit,val deadline:Long,
        var stage:Stage=Stage.SEARCH,var stageAt:Long=SystemClock.elapsedRealtime(),
        var listRun:ListRun?=null,var observedResults:List<Pair<String,String>>?=null,
        var actions:Int=0,var activeSeen:Boolean=false,var missingSince:Long=0L,
        var openedSearch:Boolean=false,var selected:Boolean=false,var fingerprint:Int=0,
        var waitUntil:Long=0L,var selectedTitle:String="",var launchAccepted:Boolean=false,
        var promptSeenAt:Long=0L,var promptCloseAt:Long=0L,var promptClosed:Boolean=false,
        var promptNeedsManualClose:Boolean=false,var searchWindowAt:Long=0L,
        var searchFocusRequested:Boolean=false,var searchObserved:Boolean=false,var playerRevealRequested:Boolean=false,
        var stremioLinkDispatched:Boolean=false,var linkedQueryObserved:Boolean=false,
        var adWindow:Int?=null,var skipResult:Boolean?=null,var adSince:Long=0L,var afterAd:Long=0L,var seekTarget:Int?=null,var seekReveals:Int=0,var backedOut:Boolean=false,var youtubeCardsLogged:Boolean=false,var playerState:String="",var stremio:StremioAttempt?=null
    )
    private data class StremioAttempt(
        val target:AppTarget,val series:StremioSeries,var episode:StremioEpisode?,val check:StremioPlaybackCheck,
        var season:Int?=series.startingSeason(episode),
        val watched:MutableMap<EpisodeNumber,StremioEpisodeRules.WatchStatus> = mutableMapOf(),
        var clickedEpisode:Boolean=false,var observed:StremioEpisodeCursor?=null,
        val player:StremioPlayer=StremioPlayer(),
        var chosenStream:StremioEpisodeRules.StreamRank?=null,
        var streamScan:StremioStreamScan?=null,var scrollContainer:AccessibilityNodeInfo?=null,
        var episodeWindow:Int?=null,var streamScanStarted:Long=0L,var streamScrollPendingAt:Long=0L,
        var watchScrollContainer:AccessibilityNodeInfo?=null,var watchViewportBeforeScroll:Int?=null
    )
    private data class StremioStream(val index:Int,val card:StremioStreamScan.Card)
    private val stremioForward=listOf(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD,AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_DOWN.id)
    private val stremioBackward=listOf(AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD,AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_UP.id)
    private val stremioScanTimeoutMs=150_000L
    private val stremioMaxScrolls=220
    private val stremioViewportTimeoutMs=4_000L
    private data class PlaybackTask(
        val control:PlaybackControl,val app:MediaApp,val target:String,val window:Int,
        val permitted:()->Boolean,val complete:(MediaOutcome)->Unit,val deadline:Long,
        var dispatched:Boolean=false,var revealed:Boolean=false,var sidebarDismissed:Boolean=false,
        var reobserved:Boolean=false,var heading:String?=null
    )
    private data class Node(val info:AccessibilityNodeInfo,val text:String,val description:String,val hint:String,val id:String,val parent:Int?){
        val label get()=text.ifBlank{description}.ifBlank{hint}
        val labels get()=listOf(text,description,hint).filter{it.isNotBlank()}
        val safe get()=!info.isPassword&&!MediaRules.unsafe(labels.joinToString(" "),id)
    }
    private data class PendingNode(val info:AccessibilityNodeInfo,val depth:Int,val parent:Int?)
    private data class SearchMatch(val title:String,val control:AccessibilityNodeInfo?)
    private val ui=Handler(Looper.getMainLooper())
    // Interactive windows are needed briefly for split panels on Quest.
    // No event stream or unrelated descendants are requested for discovery.
    private var inventoryLease=false
    private val releaseInventory=object:Runnable{
        override fun run(){
            if(!inventoryLease)return
            if(task!=null||AssistantSession.busy){ui.postDelayed(this,2500L);return}
            inventoryLease=false
            runCatching{
                val info=serviceInfo
                info.flags=info.flags and AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS.inv()
                serviceInfo=info
            }
        }
    }
    private fun youtubeRoot():AccessibilityNodeInfo?=runCatching{
        if(!AssistantSession.mediaPreauthorized)return null
        val info=serviceInfo
        val flag=AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
        if(info.flags and flag==0){
            info.flags=info.flags or flag
            serviceInfo=info
            inventoryLease=true
        }
        if(inventoryLease){
            ui.removeCallbacks(releaseInventory)
            ui.postDelayed(releaseInventory,10_000L)
        }
        YouTubeWindowAccess.root(this)
    }.getOrNull()
    private fun taskRoot(t:Task)=if(t.listRun!=null)youtubeRoot() else getRootInActiveWindow(0)
    internal fun voiceTarget():PlaybackTarget? {
        val active=activePlaybackTarget()
        if(active!=null&&active.packageName!=vr)return active
        return youtubeRoot()?.let{PlaybackTarget(MediaApp.YOUTUBE,vr,it.windowId)}
    }

    // Only the existing, authorized background voice session may enroll a
    // manually opened player. Explicit requests have their own short deadline.
    private val vr="com.google.android.apps.youtube.vr.oculus"
    private class AdWatch(val window:Int,var title:String?,val epoch:Long,val thread:String,val grant:Long){
        val cadence=YouTubeAdCadence()
    }
    private var adWatch:AdWatch?=null
    private val adTick=Runnable{watchAd()}
    // Rebinding accessibility must not let the same session click twice.
    private companion object { val adGate=YouTubeAdGate() }
    private var nextAdProbe=0L
    private fun endAds(){
        ui.removeCallbacks(adTick)
        adWatch=null
    }
    private fun adControlsAllowed()=AssistantSession.mediaPreauthorized&&!AssistantSession.mediaSettingsOpen&&
        !VisionCapture.capturing()&&getSystemService(android.os.PowerManager::class.java).isInteractive
    private fun allowedAds()=AssistantSession.autoSkipAds&&adControlsAllowed()&&BackgroundVoiceService.adSession()!=0L&&
        AssistantSession.voiceModeActive&&AssistantSession.backgroundAllowed
    private fun watch(window:Int,title:String?,delay:Long){
        endAds()
        adGate.watching(SystemClock.elapsedRealtime())
        adWatch=AdWatch(window,title,AssistantSession.nativePermissionEpoch,
            AssistantSession.activeThreadId(),BackgroundVoiceService.adSession())
        ui.postDelayed(adTick,delay)
    }
    internal fun mediaPulse(grant:Long,now:Long,audible:()->Boolean){
        adGate.session(grant)
        if(now<nextAdProbe||adWatch!=null||AssistantSession.busy||!canCloseMediaWindow()||
            !adGate.canMonitor(now,AssistantSession.autoSkipAds)||!allowedAds())return
        nextAdProbe=now+1800L
        if(!runCatching{audible()&&!RoomActivity.focusedMixerOnly()}.getOrDefault(false))return
        // A background probe only reads a visible YouTube VR window while
        // media is playing. Never navigate, reveal controls or select a tile.
        runCatching{
            clearCache()
            val root=youtubeRoot()?:return
            val screen=youtubeUi(collect(root,vr))
            if(!screen.adPlayer()||!allowedAds()||AssistantSession.busy)return
            // Only a visible ad needs an immediate recheck of the control.
            val ad=screen.playerAdVisible()
            watch(root.windowId,screen.playerHeading().takeUnless{ad},if(ad)0L else 1800L)
        }
    }
    private fun armAds(t:Task,window:Int){
        if(t.target!=vr||!allowedAds()||t.selectedTitle.isBlank())return
        adGate.session(BackgroundVoiceService.adSession())
        adGate.resume()
        watch(window,t.selectedTitle,1500L)
    }
    private fun live(w:AdWatch)=adWatch===w&&allowedAds()&&w.grant==BackgroundVoiceService.adSession()&&
        adGate.canMonitor(SystemClock.elapsedRealtime(),AssistantSession.autoSkipAds)&&
        w.epoch==AssistantSession.nativePermissionEpoch&&w.thread==AssistantSession.activeThreadId()
    // null means no action, false a rejected click, true an accepted click.
    // Either dispatch consumes the opportunity for this ad.
    private fun skip(nodes:List<Node>,screen:YouTubeUi,title:String?,window:Int,explicit:Boolean=false,
                     selection:Boolean=false,valid:()->Boolean):Boolean?{
        if(!valid())return null
        val part=screen.adPart()
        fun permitted()=adGate.canAttempt(window,explicit,part,selection,AssistantSession.autoSkipAds)
        if(!permitted())return null
        val expected=title?:screen.playerHeading()
        fun control(view:YouTubeUi)=view.skipControl(expected)?:title?.let{view.skipAd(it,true)}
        val choice=control(screen)?:return null
        clearCache()
        val root=youtubeRoot()?.takeIf{it.windowId==window}?:return null
        val fresh=collect(root,vr)
        val current=youtubeUi(fresh)
        if(current.playerHeading()!=screen.playerHeading()||current.adPart()!=part)return null
        val index=control(current)?:return null
        val button=fresh[index].info
        if(nodes[choice].info!=button||button.windowId!=window||!eligible(button,vr)||
            !supports(button,AccessibilityNodeInfo.ACTION_CLICK))return null
        if(youtubeRoot()?.windowId!=window||!valid()||!permitted())return null
        adGate.attempt(window,part)
        val accepted=button.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        android.util.Log.i("QuestYouTube","skip_accepted="+accepted)
        return accepted
    }
    private fun watchAd(){
        val w=adWatch?:return
        try{
            if(!live(w)||task!=null)return endAds()
            if(playback!=null||AssistantSession.busy){ui.postDelayed(adTick,1000L);return}
            clearCache()
            val root=youtubeRoot()?.takeIf{it.windowId==w.window}?:return endAds()
            val nodes=collect(root,vr)
            if(nodes.any{it.info.isPassword||it.info.isEditable})return endAds()
            val screen=youtubeUi(nodes)
            val heading=screen.playerHeading()
            if(w.title!=null&&heading!=null&&MediaRules.normalized(w.title.orEmpty())!=heading)return endAds()
            val now=SystemClock.elapsedRealtime()
            val identified=w.title?.let{screen.samePlayer(it,true)&&heading!=null}==true
            val recognized=identified||screen.adPlayer()
            val ad=screen.playerAdVisible()
            val delay=w.cadence.next(now,recognized,ad){
                ContinuousVoice.playing(this)&&!RoomActivity.focusedMixerOnly()
            }?:return endAds()
            if(recognized&&ad){
                skip(nodes,screen,w.title,w.window){live(w)&&!AssistantSession.busy}
            }else if(recognized&&heading!=null){
                w.title=heading
                adGate.content(w.window)
            }
            ui.postDelayed(adTick,delay)
        }catch(_:Exception){endAds()}
    }
    private fun advanceSkip(t:Task,run:ListRun,nodes:List<Node>,screen:YouTubeUi,now:Long){
        val window=nodes.first().info.windowId
        if(screen.prompt()!=YouTubeUi.Prompt.Absent||nodes.any{it.info.isPassword||it.info.isEditable})
            return cancelTask("A YouTube prompt is in the way.")
        if(run.skipped){
            if(!screen.playerAdVisible()&&screen.adPlayer()&&screen.playerHeading()!=null){
                adGate.content(window)
                cancelTask("The ad ended and the YouTube player is visible.",MediaEvidence.MOVED)
            }else if(screen.canRevealPlayer(now-t.stageAt,t.playerRevealRequested)){
                clearCache()
                val root=taskRoot(t)?.takeIf{it.packageName?.toString()==vr&&it.windowId==window}?:return
                val fresh=collect(root,vr)
                val reveal=youtubeUi(fresh).hiddenPlayerReveal()?:return
                if(fresh[reveal].info!=nodes[screen.hiddenPlayerReveal()?:return].info)return
                t.playerRevealRequested=true
                if(act(t,fresh[reveal].info,AccessibilityNodeInfo.ACTION_CLICK))t.waitUntil=now+350L
            }else if(now-t.stageAt>=6500L)cancelTask("I couldn't confirm the ad ended.")
            return
        }
        if(!screen.playerAdVisible()){
            if(now-t.stageAt>=1300L)cancelTask("I don't see a YouTube ad with a Skip button.")
            return
        }
        if(!adGate.canAttempt(window,true,screen.adPart()))return cancelTask("I already tried the Skip button on this ad.")
        when(skip(nodes,screen,null,window,true){task===t&&t.permitted()&&SystemClock.elapsedRealtime()<t.deadline}){
            true->{run.skipped=true;t.stageAt=now;t.waitUntil=now+450L}
            false->cancelTask("YouTube declined the Skip button.")
            null->if(now-t.stageAt>=9500L)cancelTask("YouTube didn't offer an available Skip button.")
        }
    }

    private var task:Task?=null
    private var playerJob:StremioRunner?=null
    private var sheetParent:Pair<Int,Int>?=null
    internal fun playerWindow(id:Int)=sheetParent?.takeIf{it.first==id}?.second?:id
    internal fun beginPlayer(command:PlayerCommand,target:PlaybackTarget,permitted:()->Boolean,identity:PlayerIdentity?,
                             paused:Boolean,prior:TrackSpec?,complete:(MediaOutcome)->Unit):Boolean{
        if(task!=null||playback!=null||playerJob!=null||stremioDiscovery.active||!permitted()||
            target.packageName!="com.stremio.twod"||activePlaybackTarget()!=target)return false
        endAds()
        filter(target.packageName)
        val job=StremioRunner(this,ui,target,command,permitted,identity,paused,prior,
            sheetParent?.takeIf{it.first==target.windowId}?.second,{sheetParent=it}){
            playerJob=null
            filter(null)
            complete(it)
        }
        playerJob=job
        job.start()
        return true
    }
    private var playback:PlaybackTask?=null
    private val stremioDiscovery=StremioActionDiscovery(this,ui){getRootInActiveWindow(0)}
    private val tick=Runnable{step()}
    private val playbackTick=Runnable{verifyPlayback()}
    override fun onServiceConnected(){
        super.onServiceConnected()
        MediaNavigation.attach(this)
        filter(null)
    }
    private fun filter(target:String?){
        // A nonempty package filter is retained even while idle. The idle
        // service consumes no events or node content.
        runCatching{
            val info=serviceInfo
            info.packageNames=arrayOf(target?:packageName)
            info.eventTypes=if(target==null)0 else AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED or
                AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED
            info.feedbackType=AccessibilityServiceInfo.FEEDBACK_GENERIC
            info.flags=AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS or
                (if(inventoryLease)AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS else 0)
            info.notificationTimeout=150L
            serviceInfo=info
        }
    }
    internal fun begin(request:MediaRequest,target:String,permitted:()->Boolean,status:(String)->Unit,
                       complete:(MediaOutcome)->Unit):Boolean{
        if(playerJob!=null||task!=null||playback!=null||stremioDiscovery.active||target !in request.app.packages||!permitted())return false
        endAds()
        val timeout=if(request.app==MediaApp.STREMIO&&request.episode!=null)200_000L else if(request.app==MediaApp.YOUTUBE&&request.play)145_000L else 75_000L
        task=Task(request,target,permitted,status,complete,SystemClock.elapsedRealtime()+timeout)
        if(request.pick!=null)task?.stage=Stage.RESULT else if(request.app==MediaApp.YOUTUBE)gridMemory=null
        if(target==vr&&request.play){
            adGate.session(BackgroundVoiceService.adSession())
            adGate.resume()
        }
        if(request.seekSeconds!=null)task?.stage=Stage.SEEK
        filter(target)
        status("Media navigation: waiting for "+request.app.title+" to become active.")
        ui.postDelayed(tick,if(request.pick!=null)100L else if(request.app==MediaApp.YOUTUBE)400L else 900L)
        return true
    }
    internal fun beginStremioDiscovery(target:AppTarget,allowed:()->Boolean,finished:(String,String,Boolean)->Unit):Boolean{
        if(playerJob!=null||task!=null||playback!=null||stremioDiscovery.active)return false
        endAds()
        val started=stremioDiscovery.start(target,allowed){report,status,show->
            filter(null)
            finished(report,status,show)
        }
        if(started)filter(target.packageName)
        return started
    }
    internal fun launchMedia(target:AppTarget):ActionResult {
        val t=task
        if(t==null||t.target!=target.packageName||!t.permitted())return ActionResult("unavailable","Media target changed.")
        if(t.request.pick!=null||t.request.seekSeconds!=null||
            t.request.app==MediaApp.YOUTUBE&&activePlaybackTarget()?.packageName==t.target)
            return ActionResult("executed","Checking the current media window.")
        return InstalledApps(this).launch(target)
    }
    internal fun launchAcceptanceApp(probe:AcceptanceMediaChecks.Probe,target:AppTarget):ActionResult{
        val current=task
        if(current==null||current.request!=probe.check.request||current.target!=target.packageName||
            !HeadsetAcceptance.media.isCurrent(probe)||!current.permitted())
            return ActionResult("unavailable","The media probe or its permission expired before launch.")
        return InstalledApps(this).launch(target)
    }
    internal fun showAcceptanceResults(){
        runCatching{
            HeadsetAcceptance.requestResultsDisplay()
            startActivity(Intent(this,PanelActivity::class.java).setAction(PanelActivity.SHOW_ACCEPTANCE_RESULTS)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP))
        }
    }
    override fun onAccessibilityEvent(event:AccessibilityEvent?){
        // No event text, extras or source data is collected. Polling only
        // occurs during the single armed task and only against its app.
    }
    override fun onInterrupt(){cancelTask("Android interrupted media navigation.",MediaEvidence.INTERRUPTED)}
    override fun onUnbind(intent:android.content.Intent?):Boolean{
        cancelTask("Media accessibility access was disconnected.",MediaEvidence.INTERRUPTED);MediaNavigation.detach(this)
        return super.onUnbind(intent)
    }
    override fun onDestroy(){
        cancelTask("Media accessibility access ended.",MediaEvidence.INTERRUPTED);MediaNavigation.detach(this);super.onDestroy()
    }
    internal fun cancelTask(reason:String,evidence:MediaEvidence=MediaEvidence.UNVERIFIED,player:PlaybackTarget?=null,clock:StremioPlayer.Clock?=null){
        endAds()
        sheetParent=null
        playerJob?.cancel(reason,evidence)
        stremioDiscovery.cancel(reason)
        playback?.let{p->finishPlayback(p,reason+if(p.dispatched)" Android accepted the playback command before stopping." else "",evidence)}
        val t=task?:return
        if((t.request.pick!=null||t.listRun?.page!=null)&&evidence==MediaEvidence.PLAYER_CONTROL)gridMemory?.selected=t.selectedTitle
        task=null;ui.removeCallbacks(tick);filter(null)
        if(t.listRun==null)HeadsetAcceptance.noteMedia(t.request,evidence)
        val accepted=t.listRun?.dispatched==true&&evidence in setOf(MediaEvidence.UNVERIFIED,MediaEvidence.STOPPED,MediaEvidence.INTERRUPTED)
        val detail=when{
            !accepted->reason
            t.listRun?.seek?.started==true&& !t.selected->"YouTube accepted a sidebar scroll. "+reason
            else->"Android accepted the YouTube action. "+reason
        }
        t.complete(MediaOutcome(detail,evidence,player,t.searchObserved,t.stremio?.observed,
            moviePlaying=t.stremio?.check?.let{it.movie&&it.movieConfirmed&&it.playbackObserved}==true,clock=clock))
    }
    internal fun markLaunchAccepted(){task?.launchAccepted=true}
    internal fun openStremioSeries(request:MediaRequest,target:AppTarget,series:StremioSeries,episode:StremioEpisode?,
                                   check:StremioPlaybackCheck,choice:StremioBackground.Choice?):Boolean{
        val t=task?:return false
        if(request.app!=MediaApp.STREMIO||t.request!=request||t.target!=target.packageName||!t.permitted())return false
        val movie=series.movieYear!=null&&check.movie
        if(choice!=null&&(episode!=null||movie)&&request.play){
            check.stopAt="launch-player"
            if(StremioLinks.play(this,target,choice)==StremioLinks.Dispatch.DISPATCHED){
                check.link="player-dispatched"
                check.directDispatched=true
                check.episode=episode?.number
                check.streamScan="background"
                check.streamComparison=choice.comparison
                check.candidates=choice.count
                check.candidateWithQuality=true
                check.candidateWithSeeds=choice.rank.seeds!=null
                check.uniqueRankedStream=true
                check.selectedRank=choice.rank
                t.stremio=StremioAttempt(target,series,episode,check,chosenStream=choice.rank)
                move(t,Stage.STREMIO_PLAYER,"opening the selected stream directly. Checking playback.",1500)
                return true
            }
            check.background="dispatch-rejected"
            if(!t.permitted())return false
        }
        if(check.movie||request.recovery!=null)return false
        check.stopAt="launch-episode"
        val link=StremioLinks.openEpisode(this,target,series.id,episode?.number)
        check.link=link.name.lowercase()
        if(link!=StremioLinks.Dispatch.DISPATCHED){
            if(episode==null||StremioLinks.openEpisode(this,target,series.id,null)!=StremioLinks.Dispatch.DISPATCHED)return false
            check.link="series-fallback-dispatched"
        }
        check.stopAt="waiting-for-stremio-window"
        check.episode=episode?.number
        t.stremio=StremioAttempt(target,series,episode,check)
        move(t,if(episode==null)Stage.STREMIO_ORDER else Stage.STREMIO_EPISODE,
            if(episode==null)"checking episode order and watched status." else "opening "+episode.number.label+".",1500)
        return true
    }
    internal fun openStremioSearch(request:MediaRequest,target:AppTarget):Boolean{
        val t=task?:return false
        if(request.app!=MediaApp.STREMIO||t.request!=request||t.target!=target.packageName||
            t.stage!=Stage.SEARCH||!t.permitted())return false
        if(StremioLinks.open(this,target,StremioPage.SEARCH,request.query)!=StremioLinks.Dispatch.DISPATCHED)return false
        t.stremioLinkDispatched=true
        move(t,Stage.RESULT,"Stremio search requested. Checking the displayed result.",1500L)
        return true
    }
    internal fun cancelByUser(){
        adGate.stop()
        endAds()
        sheetParent=null
        playerJob?.cancel("Stopped Stremio controls.",MediaEvidence.STOPPED)
        stremioDiscovery.cancel("Stremio discovery stopped by you. Partial results were saved.")
        playback?.let{p->
            HeadsetAcceptance.note(HeadsetAcceptance.Signal.MEDIA_STOPPED)
            finishPlayback(p,if(p.dispatched)"Stopped checking playback. Android accepted "+p.control.title+" before Stop."
                else "Playback command stopped.",MediaEvidence.STOPPED)
        }
        val t=task?:return
        val evidence=when {
            t.listRun!=null -> ""
            t.stremio?.chosenStream!=null -> " Android accepted a stream selection before Stop."
            t.stremio?.observed!=null -> " The episode was identified in Stremio."
            t.stage==Stage.VERIFY -> " Play was requested. Playback state is unverified."
            t.selected -> " Android accepted the matching result selection."
            t.stremioLinkDispatched -> " Android accepted the Stremio search link."
            t.stage==Stage.RESULT -> " The search query was submitted or matching results were observed."
            t.stage==Stage.SUBMIT -> " The search text was present or accepted by Android."
            t.openedSearch -> " Android accepted the Search control."
            t.activeSeen -> " The selected app became active."
            t.launchAccepted -> " Android accepted the app launch request."
            else -> ""
        }
        cancelTask("Stopped media navigation."+evidence,MediaEvidence.STOPPED)
    }
    internal fun canCloseMediaWindow()=task==null&&playerJob==null&&playback==null&&!stremioDiscovery.active
    // For an explicit "this window" request, bind only the active root's identity.
    internal fun focusedPanel():Pair<String,Int>?=runCatching{
        val root=getRootInActiveWindow(0)?:return null
        val pkg=root.packageName?.toString()?:return null
        pkg to root.windowId
    }.getOrNull()
    internal fun activePlaybackTarget():PlaybackTarget?=runCatching{
        val root=getRootInActiveWindow(0)?:return null
        val target=root.packageName?.toString()?:return null
        val app=MediaApp.entries.firstOrNull{target in it.packages}?:return null
        PlaybackTarget(app,target,root.windowId)
    }.getOrNull()
    private class ListRun(val command:YouTubeListRequest) {
        val seek=YouTubeSidebarSeek()
        var panel=command as? YouTubeSidebar
        var accepted:YouTubeUi.Sidebar.Ready?=null
        var page:YouTubeUi.Browse?=null
        var skipped=false
        val dispatched get()=page!=null||accepted!=null||skipped||seek.started
    }
    private fun scrollAction(node:AccessibilityNodeInfo,down:Boolean):Int? {
        val direction=if(down)AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_DOWN.id
            else AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_UP.id
        val page=if(down)AccessibilityNodeInfo.AccessibilityAction.ACTION_PAGE_DOWN.id
            else AccessibilityNodeInfo.AccessibilityAction.ACTION_PAGE_UP.id
        val forward=if(down)AccessibilityNodeInfo.ACTION_SCROLL_FORWARD else AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
        return listOf(direction,page,forward).firstOrNull{supports(node,it)}
    }

    private fun advanceList(t:Task,run:ListRun,nodes:List<Node>,now:Long) {
        val view=youtubeUi(nodes)
        if(run.command==YouTubeSkipAd)return advanceSkip(t,run,nodes,view,now)
        // Resolve once. A replacement screen after a click is evidence only,
        // never a new destination for the same command.
        if(!run.dispatched&&run.panel==null&&nodes.any{it.id.endsWith("/engagement_panel_top_level_container")}&&
            nodes.any{it.id.endsWith("/panel2_content_section_list")})
            run.panel=(run.command as? YouTubeBrowse)?.inSidebar()
        run.panel?.let{return advanceSidebar(t,run,it,view,nodes,now)}
        val command=run.command as YouTubeBrowse
        val before=run.page
        if(before!=null){
            if(command is YouTubeBrowse.Play){
                if(view.prompt()!=YouTubeUi.Prompt.Absent)return cancelTask("A YouTube prompt interrupted playback verification.")
                advance(t,nodes,now)
            }else if(command is YouTubeBrowse.Scroll){
                val after=view.browse()
                if(after!=null&&after.movedFrom(before,command.down)){
                    val direction=if(command.down)"down" else "up"
                    cancelTask("Scrolled $direction on "+before.location()+".",MediaEvidence.MOVED)
                }else if(after!=null&&after.changedFrom(before)&&now-t.stageAt>=1000L)
                    cancelTask("The visible videos changed. I couldn't verify the direction.")
                else if(now-t.stageAt>=2300L)
                    cancelTask("I couldn't confirm movement. You may be at the edge of the list.")
            }
            return
        }
        val page=view.browse()
        if(page==null){
            // Retain the existing Back-and-restore flow only on a verified
            // player. A live list never needs to belong to a previous search.
            val g=gridMemory
            if(t.request.pick!=null&&g?.selected!=null&&sameGrid(t,nodes,g.titles)&&
                nodes.any{it.id.endsWith("/player_ui_container")}&&view.samePlayer(requireNotNull(g.selected))&&
                !view.playerAdVisible()&&view.prompt()==YouTubeUi.Prompt.Absent){
                t.listRun=null
                t.stage=Stage.RESULT
                advance(t,nodes,now)
                return
            }
            if(now-t.stageAt<1200L&&nodes.none{it.info.isEditable||it.id.endsWith("/player_ui_container")})return
            android.util.Log.i("QuestYouTube","list_unavailable nodes="+nodes.size+" collections="+
                nodes.count{it.info.collectionInfo!=null}+" scrollable="+nodes.count{it.info.isScrollable}+
                " play_labels="+nodes.count{it.labels.any{l->l.endsWith("Play video",true)}}+
                " results="+nodes.any{it.id.endsWith("/results_recycler_view")})
            return cancelTask("I can't identify a video list here. Bring up YouTube Home, search results or the video sidebar.")
        }
        val choice=command.choose(page)
        if(choice is YouTubeBrowse.Choice.Missing)return cancelTask(choice.reason)
        choice as YouTubeBrowse.Choice.Ready
        clearCache()
        val root=taskRoot(t)
        if(root==null||root.windowId!=t.request.contextWindow||root.packageName?.toString()!=vr||!t.permitted())
            return cancelTask("YouTube lost focus before I could act.",MediaEvidence.INTERRUPTED)
        val fresh=collect(root,vr)
        val current=youtubeUi(fresh)
        if(current.browse()!=page||fresh[choice.node].info!=nodes[choice.node].info)
            return cancelTask("The YouTube list changed. Please repeat the request.")
        val node=fresh[choice.node].info
        val action=when(command){
            is YouTubeBrowse.Play->AccessibilityNodeInfo.ACTION_CLICK
            is YouTubeBrowse.Scroll->scrollAction(node,command.down)
                ?:return cancelTask("YouTube doesn't offer scrolling in that direction here.")
        }
        if(!act(t,node,action))return
        run.page=page
        t.stageAt=SystemClock.elapsedRealtime()
        if(command is YouTubeBrowse.Play){
            t.selected=true
            t.selectedTitle=requireNotNull(choice.title)
            t.fingerprint=fingerprint(fresh)
            t.stage=Stage.VERIFY
            t.waitUntil=t.stageAt+300L
            // Save exactly what was chosen. Without a confirmed query, only
            // an identical result set can be restored after a verified player.
            val prior=gridMemory
            val query=prior?.takeIf{sameGrid(t,fresh,it.titles)&&it.identities==page.identities&&
                current.searchMatches(it.query)}?.query.orEmpty()
            gridMemory=if(page.results)Grid(vr,root.windowId,page.videos.map{it.title},page.identities,query,
                AssistantSession.account?.id,AssistantSession.nativePermissionEpoch,AssistantSession.activeThreadId(),now) else null
        }else{
            gridMemory=null
            t.waitUntil=t.stageAt+400L
        }
        android.util.Log.i("QuestYouTube","list_accepted="+command.javaClass.simpleName+" results="+page.results+
            " count="+page.videos.size)
    }

    internal fun beginYouTubeList(target:PlaybackTarget,command:YouTubeListRequest,allowed:()->Boolean,
                              done:(MediaOutcome)->Unit):Boolean {
        if(target.app!=MediaApp.YOUTUBE||target.packageName!=vr||task!=null||playerJob!=null||
            playback!=null||stremioDiscovery.active||!allowed())return false
        val playing=command is YouTubeSidebar.Play||command is YouTubeBrowse.Play
        val pick=(command as? YouTubeBrowse.Play)?.takeIf{it.surface==YouTubeBrowse.Surface.VISIBLE}
            ?.let{MediaConversation.Pick(index=it.index-1)}
        val request=MediaRequest(MediaApp.YOUTUBE,"",playing,false,pick=pick,contextWindow=target.windowId)
        if(playing){
            adGate.session(BackgroundVoiceService.adSession())
            adGate.resume()
        }
        val previous=adWatch?.takeIf{!playing&&it.window==target.windowId}
        endAds()
        val finish:(MediaOutcome)->Unit={result->
            // A sidebar scroll or dismissal doesn't select another video.
            if(previous!=null&&allowedAds()&&result.evidence !in setOf(MediaEvidence.INTERRUPTED,MediaEvidence.STOPPED)&&
                task==null&&allowed()&&voiceTarget()==target){
                adWatch=previous
                ui.postDelayed(adTick,2000L)
            }
            done(result)
        }
        val now=SystemClock.elapsedRealtime()
        task=Task(request,vr,allowed,{},finish,now+when{playing->110_000L;command==YouTubeSkipAd->18_000L;else->5_000L},
            stage=Stage.VERIFY,stageAt=now,activeSeen=true,listRun=ListRun(command))
        filter(vr)
        ui.post(tick)
        return true
    }

    private fun advanceSidebar(t:Task,run:ListRun,request:YouTubeSidebar,view:YouTubeUi,nodes:List<Node>,now:Long) {
        val before=run.accepted
        if(before!=null){
            when(val command=request){
                YouTubeSidebar.Close->if(view.sidebarClosed(before.heading))
                    cancelTask("The YouTube sidebar is closed.",MediaEvidence.MENU)
                is YouTubeSidebar.Scroll->if(view.sidebarMoved(before))
                    cancelTask(if(command.down)"Scrolled down in the YouTube sidebar." else "Scrolled up in the YouTube sidebar.",MediaEvidence.MOVED)
                is YouTubeSidebar.Play->{
                    // Verification only. The existing ad and bare-player checks
                    // may expose controls, but must never play the tile twice.
                    if(view.prompt()!=YouTubeUi.Prompt.Absent)return cancelTask("A YouTube prompt interrupted playback verification.")
                    advance(t,nodes,now)
                }
            }
            return
        }
        // Keep the original ordinal bound to this window even when the first
        // scroll moves the panel header out of the accessibility hierarchy.
        val effective=if(request is YouTubeSidebar.Play){
            val page=when(val result=view.sidebar(YouTubeSidebar.Scroll(true))){
                is YouTubeUi.Sidebar.Missing->return cancelTask(result.reason)
                is YouTubeUi.Sidebar.Ready->result
            }
            run.seek.next(request.index,page)?:kotlin.run {
                if(run.seek.started&&now-t.stageAt<2300L)return
                return cancelTask("I couldn't track video ${request.index} across the sidebar. No video was selected.")
            }
        }else request
        fun plan(screen:YouTubeUi,snapshot:List<Node>)=screen.sidebar(effective){index,down->
            scrollAction(snapshot[index].info,down)!=null
        }
        val chosen=when(val choice=plan(view,nodes)){
            is YouTubeUi.Sidebar.Missing->return cancelTask(choice.reason)
            is YouTubeUi.Sidebar.Ready->choice
        }
        clearCache()
        val root=taskRoot(t)
        if(root==null||root.packageName?.toString()!=vr||root.windowId!=t.request.contextWindow||!t.permitted())
            return cancelTask("YouTube lost focus before the sidebar action.",MediaEvidence.INTERRUPTED)
        val fresh=collect(root,vr)
        if(plan(youtubeUi(fresh),fresh)!=chosen||fresh[chosen.node].info!=nodes[chosen.node].info)
            return cancelTask("The YouTube sidebar changed. Please repeat the request.")
        val node=fresh[chosen.node].info
        val action=when(chosen.action){
            YouTubeUi.SidebarAction.DISMISS->AccessibilityNodeInfo.AccessibilityAction.ACTION_DISMISS.id
            YouTubeUi.SidebarAction.CLOSE,YouTubeUi.SidebarAction.PLAYER,YouTubeUi.SidebarAction.PLAY->AccessibilityNodeInfo.ACTION_CLICK
            YouTubeUi.SidebarAction.DOWN,YouTubeUi.SidebarAction.UP->{
                val down=chosen.action==YouTubeUi.SidebarAction.DOWN
                scrollAction(node,down)?:return cancelTask("YouTube didn't expose an available scroll action in that direction.")
            }
        }
        if(!act(t,node,action))return
        t.stageAt=SystemClock.elapsedRealtime()
        if(request is YouTubeSidebar.Play&&effective is YouTubeSidebar.Scroll){
            run.seek.scrolled(request.index,chosen)
            t.waitUntil=t.stageAt+700L
            android.util.Log.i("QuestYouTube","sidebar_seek=true rows="+chosen.rows.size)
            return
        }
        run.accepted=chosen
        t.waitUntil=t.stageAt+when(request){
            YouTubeSidebar.Close->1350L
            is YouTubeSidebar.Scroll->500L
            is YouTubeSidebar.Play->{
                t.selected=true
                t.selectedTitle=requireNotNull(chosen.title)
                t.fingerprint=fingerprint(fresh)
                gridMemory=null
                300L
            }
        }
        val outer=fresh[chosen.node].id.endsWith("/engagement_panel_top_level_container")
        android.util.Log.i("QuestYouTube","sidebar_accepted="+chosen.action.name+" outer="+outer)
    }

    // Resolve only the approved VR panel for explicit playback controls.
    // Stremio, general navigation and global Back still require the active root.
    private fun playbackRoot(pkg:String)=if(pkg==vr)youtubeRoot() else getRootInActiveWindow(0)
    internal fun beginPlayback(control:PlaybackControl,target:PlaybackTarget,permitted:()->Boolean,complete:(MediaOutcome)->Unit):Boolean{
        if(playerJob!=null||task!=null||playback!=null||stremioDiscovery.active||!permitted())return false
        try {
            if(target.app==MediaApp.YOUTUBE)clearCache()
            val root=playbackRoot(target.packageName)
            val app=target.app
            if(root==null||root.packageName?.toString()!=target.packageName||root.windowId!=target.windowId||
                target.packageName !in app.packages){
                complete(MediaOutcome("The approved "+app.title+" player changed before "+control.title+".",MediaEvidence.INTERRUPTED))
                return true
            }
            val p=PlaybackTask(control,app,target.packageName,target.windowId,permitted,complete,SystemClock.elapsedRealtime()+6_000L)
            playback=p
            dispatchPlayback(p,collect(root,target.packageName))
        }catch(_:Exception){
            val p=playback
            if(p!=null)finishPlayback(p,"The player could not be checked."+if(p.dispatched)" Android accepted "+control.title+"." else "")
            else complete(MediaOutcome("The active player could not be inspected."))
        }
        return true
    }
    // A button may disappear between the two observations. One fresh look is
    // allowed before any playback click, within the original time and reveal limits.
    private fun reobserve(p:PlaybackTask,view:YouTubeUi):Boolean {
        if(playback!==p||!p.permitted()||!isPlaybackWindow(playbackRoot(p.target),p)||
            !view.canReobserve(p.target,p.heading,p.deadline-SystemClock.elapsedRealtime(),p.reobserved,p.dispatched))return false
        p.reobserved=true
        android.util.Log.i("QuestYouTube","control_reobserve=true")
        ui.postDelayed(playbackTick,180L)
        return true
    }
    // The verification path only reveals controls. It never replays Pause or Resume.
    private fun revealPlayer(p:PlaybackTask,nodes:List<Node>,youtube:YouTubeUi,reveal:Int){
        val root=playbackRoot(p.target)
        if(!isPlaybackWindow(root,p))return finishPlayback(p,"The YouTube window changed.")
        val fresh=collect(requireNotNull(root),p.target)
        val view=youtubeUi(fresh)
        val index=view.controlReveal(p.target,p.revealed,p.sidebarDismissed)
        if((index==null||fresh[index].info!=nodes[reveal].info)&&reobserve(p,view))return
        if(index==null||view.conflictsWith(p.heading)||fresh[index].info!=nodes[reveal].info||!p.permitted()||SystemClock.elapsedRealtime()>=p.deadline||
            !isPlaybackWindow(playbackRoot(p.target),p))
            return finishPlayback(p,"The player changed before its controls could be shown.")
        // On Quest the first action with an engagement panel open
        // dismisses it. Only a newly verified bare player may follow.
        if((view.hiddenPlayerReveal()!=null)!=(youtube.hiddenPlayerReveal()!=null))
            return finishPlayback(p,"YouTube controls changed before the action.")
        if(view.hiddenPlayerReveal()!=null)p.revealed=true else p.sidebarDismissed=true
        if(!fresh[index].info.performAction(AccessibilityNodeInfo.ACTION_CLICK))
            return finishPlayback(p,"YouTube declined to show the controls.")
        // The sidebar can disappear from the tree while the player
        // is still animating. A second action at 350 ms was ignored.
        ui.postDelayed(playbackTick,if(p.revealed)350L else 1350L)
    }
    private fun dispatchPlayback(p:PlaybackTask,nodes:List<Node>){
        if(p.dispatched)return
        val app=p.app
        val control=p.control
        val youtube=if(app==MediaApp.YOUTUBE)youtubeUi(nodes) else null
        if(youtube!=null){
            if(youtube.conflictsWith(p.heading))return finishPlayback(p,"The YouTube title changed.")
            if(p.heading==null)p.heading=youtube.playerHeading()
            val reveal=youtube.controlReveal(p.target,p.revealed,p.sidebarDismissed)
            android.util.Log.i("QuestYouTube","control="+control.name+" nodes="+nodes.size+
                " reveal="+(reveal!=null)+" ad="+youtube.playerAdVisible()+" button="+observedPlaybackControl(nodes,p)?.name+" shape="+youtube.controlShape())
            if(youtube.playerAdVisible())return finishPlayback(p,"YouTube is showing an ad. The video was left unchanged.")
            if(reveal!=null)return revealPlayer(p,nodes,youtube,reveal)
            if((p.revealed||p.sidebarDismissed)&&observedPlaybackControl(nodes,p)==null&&p.deadline-SystemClock.elapsedRealtime()>2300L){
                ui.postDelayed(playbackTick,250L)
                return
            }
        }
        if(!hasPlayerEvidence(nodes)){
            finishPlayback(p,"The active "+app.title+" window did not expose identifiable player controls.")
            return
        }
        val available=observedPlaybackControl(nodes,p)
        if(available!=control){
            val detail=if(available!=null)
                app.title+" already shows "+available.visibleTitle+"."
            else "No unique "+control.title+" control is available in the active "+app.title+" player."
            finishPlayback(p,detail)
            return
        }
        val current=playbackRoot(p.target)
        val fresh=if(isPlaybackWindow(current,p))collect(requireNotNull(current),p.target) else emptyList()
        val button=playbackTarget(fresh,p,control).singleOrNull()
        val updated=if(app==MediaApp.YOUTUBE)youtubeUi(fresh) else null
        val observed=observedPlaybackControl(fresh,p)
        if(updated!=null&&observed==null&&reobserve(p,updated))return
        if(!p.permitted()||SystemClock.elapsedRealtime()>=p.deadline||
            updated!=null&&(updated.playerAdVisible()||updated.conflictsWith(p.heading))||
            !hasPlayerEvidence(fresh)||observed!=control||button==null||!isPlaybackWindow(playbackRoot(p.target),p)){
            if(updated!=null)android.util.Log.i("QuestYouTube","control_guard_changed=true button="+observed?.name+
                " ad="+updated.playerAdVisible()+" heading_changed="+updated.conflictsWith(p.heading))
            finishPlayback(p,"The player, control or permission changed before "+control.title+".")
            return
        }
        if(!button.performAction(AccessibilityNodeInfo.ACTION_CLICK)){
            if(updated!=null)android.util.Log.i("QuestYouTube","control_rejected=true")
            finishPlayback(p,"Android rejected "+control.title+" in "+app.title+".")
            return
        }
        p.dispatched=true
        p.revealed=false
        p.sidebarDismissed=false
        filter(p.target)
        ui.postDelayed(playbackTick,400L)
    }
    private fun hasPlayerEvidence(nodes:List<Node>)=
        nodes.none{it.info.isPassword||it.info.isEditable&&MediaRules.unsafe(it.hint+" "+it.description,it.id)}&&
            nodes.any{it.safe&&MediaRules.playerEvidence(it.label,it.id)}
    private fun playbackTarget(nodes:List<Node>,p:PlaybackTask,control:PlaybackControl):List<AccessibilityNodeInfo>{
        val view=if(p.target==vr)youtubeUi(nodes) else null
        return nodes.mapIndexedNotNull{i,n->
            if(n.safe&&n.labels.any{MediaRules.playbackButton(it)==control}&&view?.inEngagementPanel(i)!=true)
                clickTarget(n,p.target) else null
        }.distinct()
    }
    private fun observedPlaybackControl(nodes:List<Node>,p:PlaybackTask)=MediaRules.uniquePlaybackControl(
        playbackTarget(nodes,p,PlaybackControl.PAUSE).size,playbackTarget(nodes,p,PlaybackControl.RESUME).size)
    private fun isPlaybackWindow(root:AccessibilityNodeInfo?,p:PlaybackTask)=
        root!=null&&root.packageName?.toString()==p.target&&root.windowId==p.window
    private fun finishPlayback(p:PlaybackTask,detail:String,evidence:MediaEvidence=MediaEvidence.UNVERIFIED){
        if(playback!==p)return
        playback=null
        ui.removeCallbacks(playbackTick)
        filter(null)
        if(p.app==MediaApp.YOUTUBE)android.util.Log.i("QuestYouTube","control_result="+evidence.name+" dispatched="+p.dispatched)
        p.complete(MediaOutcome(detail,evidence))
    }
    private fun verifyPlayback(){
        val p=playback?:return
        val accepted=if(p.dispatched)"Android accepted "+p.control.title+" in "+p.app.title+". " else ""
        if(!p.permitted()||SystemClock.elapsedRealtime()>=p.deadline){
            finishPlayback(p,accepted+"Playback state was not verified.",
                if(!p.permitted())MediaEvidence.INTERRUPTED else MediaEvidence.UNVERIFIED)
            return
        }
        try{
            if(p.app==MediaApp.YOUTUBE)clearCache()
            val root=playbackRoot(p.target)
            if(!isPlaybackWindow(root,p)){
                finishPlayback(p,accepted+"The player lost focus before verification.",MediaEvidence.INTERRUPTED)
                return
            }
            val nodes=collect(requireNotNull(root),p.target)
            if(!p.dispatched)return dispatchPlayback(p,nodes)
            if(p.app==MediaApp.YOUTUBE){
                val view=youtubeUi(nodes)
                if(view.conflictsWith(p.heading))return finishPlayback(p,"The YouTube title changed during verification.")
                if(view.playerAdVisible())return finishPlayback(p,"An ad appeared before playback could be verified.")
                val reveal=view.controlReveal(p.target,p.revealed,p.sidebarDismissed)
                if(reveal!=null&&observedPlaybackControl(nodes,p)==null&&p.deadline-SystemClock.elapsedRealtime()>650L){
                    android.util.Log.i("QuestYouTube","verify_reveal=true nodes="+nodes.size)
                    return revealPlayer(p,nodes,view,reveal)
                }
            }
            val opposite=p.control.opposite()
            if(hasPlayerEvidence(nodes)&&observedPlaybackControl(nodes,p)==opposite){
                HeadsetAcceptance.note(if(p.control==PlaybackControl.PAUSE)HeadsetAcceptance.Signal.PAUSED
                    else HeadsetAcceptance.Signal.RESUMED)
                val paused=p.control==PlaybackControl.PAUSE
                finishPlayback(p,p.app.title+" now shows "+opposite.visibleTitle+". "+
                    (if(paused)"Playback appears paused." else "Playback appears active."),
                    if(paused)MediaEvidence.PAUSED else MediaEvidence.RESUMED)
                return
            }
            ui.postDelayed(playbackTick,400L)
        }catch(_:Exception){finishPlayback(p,accepted+"The playback state could not be inspected.")}
    }
    private fun move(t:Task,stage:Stage,detail:String,delay:Long=700L){
        if(t.request.app==MediaApp.YOUTUBE)android.util.Log.i("QuestYouTube","stage="+stage.name)
        t.stage=stage;t.stageAt=SystemClock.elapsedRealtime();t.waitUntil=t.stageAt+delay
        t.status("Media navigation: "+detail)
    }
    private fun collect(root:AccessibilityNodeInfo,target:String):List<Node>{
        val result=mutableListOf<Node>()
        val queue=java.util.ArrayDeque<PendingNode>()
        queue.add(PendingNode(root,0,null))
        val player=target=="com.google.android.apps.youtube.vr.oculus"&&
            (task?.let(::watchingYouTubePlayer)==true||playback!=null||adWatch!=null)
        val maxDepth=if(player)28 else 14
        val budget=if(player)500 else 320
        var inspected=0
        while(queue.isNotEmpty()&&inspected<budget){
            val (node,depth,parent)=queue.removeFirst();inspected++
            if(node.packageName?.toString()!=target||!node.isVisibleToUser)continue
            // Password fields are detected but their text is never read.
            val password=node.isPassword
            val searchField=target=="com.google.android.apps.youtube.vr.oculus"&&
                (task?.stage==Stage.RESULT||task?.listRun!=null)&&node.viewIdResourceName?.endsWith("/search_input_field")==true
            val text=if(password||node.isEditable&&!node.isFocused&&!searchField)"" else node.text?.toString().orEmpty().take(240)
            val description=if(password)"" else node.contentDescription?.toString().orEmpty().take(240)
            val hint=if(password)"" else node.hintText?.toString().orEmpty().take(160)
            val index=result.size
            result.add(Node(node,text,description,hint,node.viewIdResourceName.orEmpty().take(160),parent))
            if(depth<maxDepth){
                for(j in 0 until minOf(node.childCount,60)){
                    if(queue.size+inspected>=budget)break
                    node.getChild(j,0)?.let{queue.add(PendingNode(it,depth+1,index))}
                }
            }
        }
        return result
    }
    private fun supports(node:AccessibilityNodeInfo,id:Int)=node.actionList.any{it.id==id}
    private fun eligible(node:AccessibilityNodeInfo,target:String)=node.packageName?.toString()==target&&
        node.isVisibleToUser&&node.isEnabled&&!node.isPassword&&
        !MediaRules.unsafe(node.text?.toString().orEmpty()+" "+node.contentDescription?.toString().orEmpty(),node.viewIdResourceName.orEmpty())
    private fun clickTarget(n:Node,target:String):AccessibilityNodeInfo? {
        if(!n.safe||!n.info.isEnabled)return null
        var current:AccessibilityNodeInfo?=n.info
        repeat(4){
            val node=current?:return null
            if(!eligible(node,target)||node.isEditable)return null
            if(supports(node,AccessibilityNodeInfo.ACTION_CLICK)&&node.isClickable)return node
            current=node.getParent(0)
        }
        return null
    }
    private fun unique(nodes:List<Node>,t:Task):AccessibilityNodeInfo?=
        nodes.mapNotNull{clickTarget(it,t.target)}.distinct().singleOrNull()
    private fun guard(t:Task,node:AccessibilityNodeInfo):Boolean{
        if(task!==t||!t.permitted()||SystemClock.elapsedRealtime()>=t.deadline||t.actions>=7)return false
        if(!eligible(node,t.target)||t.listRun!=null&&node.windowId!=t.request.contextWindow)return false
        // Recheck the active app and exact window immediately before any effect.
        val active=taskRoot(t)?:return false
        return active.packageName?.toString()==t.target&&active.windowId==node.windowId
    }
    private fun act(t:Task,node:AccessibilityNodeInfo,action:Int,args:Bundle?=null):Boolean{
        if(!guard(t,node)||!supports(node,action)){cancelTask("Media action not dispatched: target, consent or control changed.",MediaEvidence.INTERRUPTED);return false}
        val scroll=t.stage==Stage.STREMIO_EPISODE&&t.stremio?.streamScan!=null&&
            (action in stremioForward||action in stremioBackward)
        if(!scroll)t.actions++
        if(t.target==vr&&t.request.play&&!t.selected&&action==AccessibilityNodeInfo.ACTION_CLICK&&
            (t.listRun!=null||t.stage==Stage.RESULT))t.adWindow=node.windowId
        val ok=if(args==null)node.performAction(action) else node.performAction(action,args)
        if(!ok)cancelTask("Android rejected the media control. No automatic retry was attempted.")
        return ok
    }
    private fun editor(nodes:List<Node>,t:Task):Node? {
        val inputs=nodes.filter{it.safe&&it.info.isEnabled&&it.info.isEditable&&supports(it.info,AccessibilityNodeInfo.ACTION_SET_TEXT)}
        val identified=inputs.filter{MediaRules.searchField(it.hint+" "+it.description,it.id)}
        return when{
            identified.size==1->identified.single()
            identified.isNotEmpty()->identified.filter{it.info.isFocused}.singleOrNull()
            t.openedSearch->inputs.filter{it.info.isFocused}.singleOrNull()
            else->null
        }
    }
    private fun youtubeUi(nodes:List<Node>):YouTubeUi=YouTubeUi(nodes.map{n->
        val info=n.info
        val pane=if(info.isPassword)"" else info.paneTitle?.toString().orEmpty().take(160)
        val scroll=info.isScrollable||scrollAction(info,true)!=null||scrollAction(info,false)!=null
        YouTubeUi.Node(n.parent,n.labels+listOf(pane).filter{it.isNotBlank()},n.id,
            info.isClickable&&supports(info,AccessibilityNodeInfo.ACTION_CLICK),
            supports(info,AccessibilityNodeInfo.AccessibilityAction.ACTION_DISMISS.id),
            info.isEnabled,info.isEditable,info.isPassword,scroll||info.collectionInfo!=null,info.className?.toString().orEmpty(),
            Rect().also{info.getBoundsInScreen(it)}.takeUnless{it.isEmpty}
                ?.let{YouTubeUi.Bounds(it.left,it.top,it.right,it.bottom)},
            scrollable=scroll,
            selected=info.isSelected)
    })
    private fun handleYouTubePrompt(t:Task,window:Int,nodes:List<Node>,now:Long):Boolean{
        if(t.request.app!=MediaApp.YOUTUBE)return false
        val prompt=youtubeUi(nodes).prompt()
        if(prompt==YouTubeUi.Prompt.Absent){
            if(t.promptSeenAt!=0L&&t.stage==Stage.SEARCH)t.searchWindowAt=now
            t.promptSeenAt=0
            t.promptNeedsManualClose=false
            if(t.promptCloseAt!=0L&&!t.promptClosed){
                t.promptClosed=true
                t.stageAt=now
                HeadsetAcceptance.note(HeadsetAcceptance.Signal.YOUTUBE_PROMPT_CLOSED)
                t.status("Media navigation: YouTube invitation closed. Continuing.")
            }
            return false
        }
        if(t.promptClosed){
            cancelTask("The YouTube invitation returned after it was dismissed.")
            return true
        }
        if(t.promptCloseAt!=0L){
            if(now-t.promptCloseAt>=3_000L)cancelTask("YouTube continued showing the invitation after Android accepted Close.")
            return true
        }
        if(t.promptSeenAt==0L){
            t.promptSeenAt=now
            t.status("Media navigation: checking YouTube's optional sign-in invitation.")
        }
        if(prompt is YouTubeUi.Prompt.Close){
            val root=getRootInActiveWindow(0)
            if(root==null||root.packageName?.toString()!=t.target||root.windowId!=window)return true
            val fresh=collect(root,t.target)
            val current=youtubeUi(fresh).prompt()
            if(current is YouTubeUi.Prompt.Close){
                val action=if(current.dismissAction)AccessibilityNodeInfo.AccessibilityAction.ACTION_DISMISS.id
                    else AccessibilityNodeInfo.ACTION_CLICK
                if(act(t,fresh[current.index].info,action))t.promptCloseAt=now
                return true
            }
        }
        if(now-t.promptSeenAt>=20_000L){
            cancelTask("YouTube did not expose a unique Close action. Close its optional sign-in invitation and rerun Checks.")
        }else if(!t.promptNeedsManualClose&&now-t.promptSeenAt>=3_000L){
            t.promptNeedsManualClose=true
            t.status("YouTube invitation: close it in YouTube to let the check continue. No sign-in is needed.")
        }
        return true
    }
    private fun matchingResults(nodes:List<Node>,t:Task):List<SearchMatch>{
        if(t.request.app==MediaApp.YOUTUBE)return youtubeUi(nodes).videos(t.request)
            .map{match->SearchMatch(match.title,match.click?.let{nodes[it].info})}
        val candidates=nodes.filter{n->n.safe&&!n.info.isEditable&&!MediaRules.suggestion(n.id)&&
            n.labels.any{MediaRules.matches(t.request,it)}&&
            (!t.request.topic||MediaRules.videoEvidence(n.labels.joinToString(" "),n.id))}
        if(t.stremioLinkDispatched&&!t.request.play)
            return candidates.map{SearchMatch(it.labels.first{label->MediaRules.matches(t.request,label)},null)}
        return candidates.mapNotNull{n->clickTarget(n,t.target)?.let{SearchMatch(n.label,it)}}
            .distinctBy{it.control}
    }
    private fun verifyLinkedSearch(t:Task,nodes:List<Node>,now:Long):Boolean{
        if(!t.stremioLinkDispatched)return true
        val editor=nodes.filter{it.safe&&it.info.isEnabled&&it.info.isEditable&&
            supports(it.info,AccessibilityNodeInfo.ACTION_SET_TEXT)}.singleOrNull()
        t.linkedQueryObserved=MediaRules.sameSearchQuery(t.request.query,editor?.info?.text?.toString())
        if(t.linkedQueryObserved)return true
        if(now-t.stageAt>15_000L)
            cancelTask("Stremio showed an active window after the search link. The requested query remains unverified.")
        return false
    }
    private fun fingerprint(nodes:List<Node>):Int=nodes.fold(1){hash,n->31*hash+(n.id+"|"+n.label).hashCode()}
    private fun watchingYouTubePlayer(t:Task)=t.request.app==MediaApp.YOUTUBE&&
        (t.stage==Stage.PLAYER||t.stage==Stage.VERIFY||t.stage==Stage.RESULT&&t.request.pick!=null)

    private fun step(){
        val t=task?:return
        val now=SystemClock.elapsedRealtime()
        if(!t.permitted()){cancelTask("Media navigation ended: session permission changed.",MediaEvidence.INTERRUPTED);return}
        if(now>=t.deadline){
            cancelTask(if(t.listRun!=null)"I couldn't verify the YouTube action."
                else "Media navigation timed out at "+t.stage.name.lowercase()+". No further actions were taken.")
            return
        }
        try{
            // Both players replace control subtrees without reliable content events.
            if(t.stage==Stage.STREMIO_PLAYER||t.stage==Stage.SEEK||watchingYouTubePlayer(t)||
                t.target==vr&&t.stage==Stage.RESULT)clearCache()
            val root=taskRoot(t)
            if(t.listRun!=null&&(root==null||root.windowId!=t.request.contextWindow||root.packageName?.toString()!=vr)){
                cancelTask("The YouTube window changed.",MediaEvidence.INTERRUPTED)
                return
            }
            if(root==null||root.packageName?.toString()!=t.target){
                if(t.activeSeen){
                    if(t.missingSince==0L)t.missingSince=now
                    if(now-t.missingSince>2500L){cancelTask("Media navigation stopped because the selected app lost focus.",MediaEvidence.INTERRUPTED);return}
                }else if(now-t.stageAt>20_000L){
                    cancelTask("No active accessible "+t.request.app.title+" window was exposed. Open/focus its 2D window and try again.");return
                }
            }else{
                t.activeSeen=true;t.missingSince=0L
                if(now>=t.waitUntil){
                    val nodes=collect(root,t.target)
                    if(nodes.any{it.info.isPassword||it.info.isEditable&&MediaRules.unsafe(it.hint+" "+it.description,it.id)}){
                        cancelTask("Stopped at a protected or account-related form. Complete it yourself if appropriate.");return
                    }
                    if(t.stage==Stage.SEARCH&&t.searchWindowAt==0L)t.searchWindowAt=now
                    val listRun=t.listRun
                    if(nodes.isEmpty()){
                        if(listRun!=null&&now-t.stageAt>=(if(listRun.dispatched)4000L else 1200L)){
                            cancelTask("YouTube exposed no readable controls for this request.")
                            return
                        }
                        if(t.stage==Stage.SEARCH&&now-t.searchWindowAt>=20_000L)
                            cancelTask(t.request.app.title+" became active, but Android exposed no readable controls.")
                    }else if(listRun!=null)advanceList(t,listRun,nodes,now)
                    else if(!handleYouTubePrompt(t,root.windowId,nodes,now))advance(t,nodes,now)
                }
            }
        }catch(_:Exception){cancelTask("The app interface could not be inspected or controlled. No fallback input was attempted.");return}
        if(task===t)ui.postDelayed(tick,if(t.stage==Stage.STREMIO_PLAYER||t.request.app==MediaApp.YOUTUBE)300L else 650L)
    }
    private fun advanceStremio(t:Task,nodes:List<Node>,now:Long){
        val run=t.stremio?:return
        val check=run.check
        check.activeWindow=true
        val episode=run.episode
        if(t.stage==Stage.STREMIO_PLAYER){
            check.stopAt="verify-playback"
            val pause=nodes.filter{it.safe&&it.labels.any(MediaRules::pauseButton)}
                .mapNotNull{clickTarget(it,t.target)}.distinct().singleOrNull()
            val playerEvidence=hasPlayerEvidence(nodes)
            check.playerControls=check.playerControls||pause!=null||playerEvidence
            val root=nodes.first().info
            check.playerSamples++
            check.playerMaxNodes=maxOf(check.playerMaxNodes,nodes.size)
            val labels=nodes.filter{it.safe&&!it.info.isEditable}.flatMap{it.labels}
            val identified=if(check.movie)StremioPlayer.matchesMovie(labels,run.series)
                else episode!=null&&StremioPlayer.matches(labels,run.series,episode)
            val clock=StremioPlayer.clock(labels,identified)
            val advancing=clock!=null&&run.player.advancing(root.windowId,clock,now)
            check.playerClock=check.playerClock||clock!=null
            check.clockAdvanced=check.clockAdvanced||advancing
            if(check.directDispatched&&identified){
                if(check.movie)check.movieConfirmed=true else check.episodeConfirmed=true
            }
            // Only reveal the blank, noninteractive player after our own approved selection.
            // Re-read the active window before each vertical focus action.
            fun hidden(tree:List<Node>)=tree.size in 1..8&&tree.all{
                it.safe&&it.labels.isEmpty()&&!it.info.isClickable&&!it.info.isEditable&&!it.info.isScrollable
            }
            if(hidden(nodes))check.playerHiddenSamples++
            if(t.target=="com.stremio.twod"&&run.chosenStream!=null&&
                (check.directDispatched||check.streamClickAccepted)&&run.player.mayReveal(now,t.stageAt,hidden(nodes))){
                val active=getRootInActiveWindow(0)
                if(active!=null&&active.packageName?.toString()==t.target&&active.windowId==root.windowId&&
                    hidden(collect(active,t.target))&&guard(t,active)){
                    val direction=if(run.player.revealDown)GLOBAL_ACTION_DPAD_DOWN else GLOBAL_ACTION_DPAD_UP
                    run.player.revealed(now)
                    check.revealAttempts=run.player.reveals
                    t.actions++
                    val accepted=performGlobalAction(direction)
                    check.revealAccepted=check.revealAccepted||accepted
                    if(accepted)t.waitUntil=now+300
                    return
                }
            }
            val recovery=t.request.recovery
            val resume=recovery?.resume
            if(resume!=null&&identified&&clock!=null&&t.seekTarget==null&&
                kotlin.math.abs(resume.duration-clock.duration)<=30&&resume.position>clock.position+6){
                t.seekTarget=resume.position
                if(setTime(t,nodes,clock,resume.position)){
                    t.waitUntil=now+500L
                    return
                }
                if(task!==t)return
            }
            val pauseObserved=recovery==null&&pause!=null&&playerEvidence&&fingerprint(nodes)!=t.fingerprint
            if((advancing||pauseObserved&&!check.movie)&&(!check.directDispatched||identified)){
                if(!check.movie)run.observed=StremioEpisodeCursor(run.series.id,run.series.title,requireNotNull(episode).number)
                check.playbackObserved=true
                check.stopAt="playback-observed"
                val choice=requireNotNull(run.chosenStream)
                val specs=listOfNotNull(choice.seeds?.let{"$it seeders"},choice.resolution?.let{"${it}p"}).joinToString(", ")
                val comparison=when(check.streamScan){"background"->"imported provider";"visible-only"->"visible";else->"exposed"}
                val missing=check.streamComparison?.withoutSeedCount ?: 0
                val disclosure=if(missing>0)" Some streams at this resolution did not report seed counts." else ""
                val label=if(check.movie)"("+run.series.movieYear+")" else requireNotNull(episode).number.label
                val detail=if(recovery==null)" using the highest-ranked "+comparison+" stream with the reported metadata ("+specs+")."+disclosure
                    else " on a different stream ("+specs+"). The playback clock advanced."+
                        if(resume!=null&&clock!=null&&clock.position<resume.position-6)" I couldn't restore the original position." else ""
                cancelTask("Stremio is playing "+run.series.title+" "+label+detail,
                    MediaEvidence.PLAYER_CONTROL,
                    PlaybackTarget(MediaApp.STREMIO,t.target,root.windowId))
            }else if(now-t.stageAt>60_000L)cancelTask(if(check.movie)
                "Stremio opened, but I couldn't verify the movie title and an advancing playback timer."
                else if(check.clockAdvanced)
                "Stremio's playback timer advanced, but I couldn't verify the episode."
                else if(check.directDispatched)
                "I sent the selected stream directly to Stremio. I could not verify playback of the episode."
                else "Stremio accepted the stream selection. Playback remains unverified.")
            return
        }

        val byNumber=run.series.episodes.associate{it.number to MediaRules.normalized(it.title)}
        val uniqueTitles=run.series.episodes.filter{it.title.isNotBlank()}
            .groupBy{MediaRules.normalized(it.title)}.filterValues{it.size==1}.mapValues{it.value.single().number}
        val identities=nodes.map{node->
            if(!node.safe||node.info.isEditable)emptySet()
            else StremioEpisodeControls.identity(node.labels,uniqueTitles).intersect(byNumber.keys)
        }
        val seriesVisible=nodes.any{it.safe&&!it.info.isEditable&&
            it.labels.any{label->MediaRules.normalized(label)==MediaRules.normalized(run.series.title)}}
        check.seriesVisible=check.seriesVisible||seriesVisible
        if(episode==null){
            check.stopAt="resolve-watch-order"
            if(seriesVisible){
                check.watchEpisodeRows=maxOf(check.watchEpisodeRows,identities.flatten().toSet().size)
                observeWatchStates(nodes,identities,run)
                check.watchStates=maxOf(check.watchStates,run.watched.size)
            }
            val first=StremioEpisodeRules.firstNotKnownWatched(run.series.episodes,run.watched)
            if(first==null){
                cancelTask("All released episodes of "+run.series.title+" are marked watched.")
                return
            }
            if(run.watched[first.number]==StremioEpisodeRules.WatchStatus.UNWATCHED){
                if(goToEpisode(t,run,first)){
                    run.episode=first
                    check.episode=first.number
                    move(t,Stage.STREMIO_EPISODE,"opening earliest unwatched "+first.number.label+".",1500)
                }
            }else if(first.number.season!=run.season&&seriesVisible){
                if(goToEpisode(t,run,first)){
                    run.season=first.number.season
                    run.watchScrollContainer=null
                    run.watchViewportBeforeScroll=null
                    move(t,Stage.STREMIO_ORDER,"checking watched status for season "+run.season+".",1500)
                }
            }else if(now-t.stageAt>13_000L){
                cancelTask("Opened "+run.series.title+". Stremio did not expose a reliable watched status for "+
                    first.number.label+". Say which season and episode to play.")
            }else if(seriesVisible){
                scrollWatchOrder(t,run,nodes,now)
            }
            return
        }

        val matching=identities.indices.filter{identities[it]==setOf(episode.number)}
        val numbered=matching.any{i->nodes[i].labels.any{StremioEpisodeRules.episodeNumber(it)==episode.number}}
        val allNumbers=identities.flatten().toSet()
        val selected=matching.any{index->nodes[index].info.isSelected||
            nodes[index].parent?.let{nodes[it].info.isSelected}==true}
        val streamHeading=nodes.any{it.safe&&it.labels.any{label->MediaRules.normalized(label) in
            setOf("streams","available streams","select stream","choose a stream","sources")}}
        val episodeHeadingNodes=nodes.indices.mapNotNull{index->
            val node=nodes[index]
            if(!node.safe||node.info.isEditable)return@mapNotNull null
            val numbers=node.labels.asSequence().flatMap{it.lineSequence()}
                .mapNotNull{StremioEpisodeControls.heading(it,byNumber)}.toSet()
            if(numbers.isEmpty())null else index to numbers
        }
        val episodeHeadings=episodeHeadingNodes.flatMap{it.second}.toSet()
        val headingAnchors=episodeHeadingNodes.filter{it.second==setOf(episode.number)}.map{it.first}
        val streams=stremioStreams(nodes,t,streamHeading||episodeHeadings==setOf(episode.number)||run.streamScan!=null)
        val seriesConfirmed=seriesVisible||run.clickedEpisode
        val episodeConfirmed=seriesConfirmed&&(episodeHeadings==setOf(episode.number)||
            (matching.isNotEmpty()&&(selected||allNumbers==setOf(episode.number))&&
                (streamHeading||streams.isNotEmpty())))
        check.matchingEpisode=check.matchingEpisode||matching.isNotEmpty()
        check.numberedEpisode=check.numberedEpisode||numbered
        check.selectedEpisode=check.selectedEpisode||selected
        check.episodeConfirmed=check.episodeConfirmed||episodeConfirmed
        check.streamHeading=check.streamHeading||streamHeading
        check.candidates=maxOf(check.candidates,streams.size)
        check.candidateWithSeeds=check.candidateWithSeeds||streams.any{it.card.rank.seeds!=null}
        check.candidateWithQuality=check.candidateWithQuality||streams.any{it.card.rank.resolution!=null}
        if(run.streamScan!=null){
            if(nodes.first().info.windowId!=run.episodeWindow||episodeHeadings.any{it!=episode.number}){
                cancelTask("Stremio changed windows or episodes while checking streams.",MediaEvidence.INTERRUPTED)
                return
            }
            scanStremioStreams(t,run,nodes,streams,headingAnchors,now)
            return
        }

        check.stopAt=if(episodeConfirmed)"choose-stream" else "confirm-episode"
        if(episodeConfirmed){
            val container=streamScrollContainer(nodes,streams,headingAnchors)
            check.streamContainerSeen=check.streamContainerSeen||container!=null
            if(container!=null||streams.isNotEmpty()){
                run.streamScan=StremioStreamScan()
                run.scrollContainer=container?.let{nodes[it].info}
                run.episodeWindow=nodes.first().info.windowId
                run.streamScanStarted=now
                check.streamScan="scanning"
                t.waitUntil=now+1000L
                t.status("Media navigation: comparing Stremio stream quality and seed counts.")
            }else if(now-t.stageAt>15_000L){
                cancelTask("Opened "+run.series.title+" "+episode.number.label+
                    ". Stremio did not expose a stream with usable quality or seed information.")
            }
            return
        }

        if(seriesVisible&&!streamHeading&&streams.isEmpty()&&!run.clickedEpisode){
            val controls=nodes.mapIndexed{index,node->
                val usable=node.safe&&!node.info.isEditable&&eligible(node.info,t.target)
                StremioEpisodeControls.Control(node.parent,identities[index],node.labels,node.id,usable,
                    usable&&node.info.isClickable&&supports(node.info,AccessibilityNodeInfo.ACTION_CLICK))
            }
            val candidates=StremioEpisodeControls.candidates(controls,episode.number)
            check.episodeCandidates=maxOf(check.episodeCandidates,candidates.size)
            val option=candidates.singleOrNull()
            if(option!=null){
                check.episodeClickAttempted=true
                if(act(t,nodes[option].info,AccessibilityNodeInfo.ACTION_CLICK)){
                    run.clickedEpisode=true
                    check.episodeClickAccepted=true
                    move(t,Stage.STREMIO_EPISODE,"episode selected. Checking its stream list.",1500)
                }
                return
            }
        }
        if(now-t.stageAt>15_000L)cancelTask("Requested "+run.series.title+" "+episode.number.label+
            ". Stremio did not expose enough information to verify the episode and its stream list.")
    }

    private fun goToEpisode(t:Task,run:StremioAttempt,episode:StremioEpisode):Boolean{
        if(task!==t||!t.permitted()||getRootInActiveWindow(0)?.packageName?.toString()!=t.target)return false
        if(StremioLinks.openEpisode(this,run.target,run.series.id,episode.number)==StremioLinks.Dispatch.DISPATCHED)return true
        cancelTask("Stremio could not open "+episode.number.label+" from its episode link.")
        return false
    }

    private fun observeWatchStates(nodes:List<Node>,identities:List<Set<EpisodeNumber>>,run:StremioAttempt){
        val children=nodes.indices.groupBy{nodes[it].parent}
        val observed=mutableMapOf<EpisodeNumber,MutableSet<StremioEpisodeRules.WatchStatus>>()
        identities.forEachIndexed{index,ids->
            val number=ids.singleOrNull()?:return@forEachIndexed
            for(parent in generateSequence(index){nodes[it].parent}.take(3)){
                val subtree=smallBranch(parent,children)?:break
                if(subtree.flatMap{identities[it]}.toSet()!=ids)break
                val state=StremioEpisodeRules.watchStatus(subtree.flatMap{watchLabels(nodes[it])})
                if(state!=null){
                    observed.getOrPut(number){mutableSetOf()}.add(state)
                    break
                }
            }
        }
        observed.forEach{(number,states)->
            val state=states.singleOrNull()
            if(state==null)run.watched.remove(number) else run.watched[number]=state
        }
    }

    private fun watchLabels(node:Node):List<String>{
        if(!node.safe||node.info.isEditable)return emptyList()
        return node.labels+listOfNotNull(node.info.stateDescription?.toString()?.take(100))+
            node.info.actionList.mapNotNull{it.label?.toString()?.take(100)}
    }

    private fun scrollWatchOrder(t:Task,run:StremioAttempt,nodes:List<Node>,now:Long){
        val check=run.check
        val viewport=fingerprint(nodes)
        if(check.watchScrolls>=4||run.watchViewportBeforeScroll==viewport)return
        val bound=run.watchScrollContainer
        val container=if(bound==null){
            val candidates=nodes.indices.filter{index->
                val node=nodes[index]
                node.safe&&!node.info.isEditable&&eligible(node.info,t.target)&&
                    stremioForward.any{supports(node.info,it)}
            }.toSet()
            candidates.singleOrNull{index->
                generateSequence(nodes[index].parent){nodes[it].parent}.none{it in candidates}
            }?.let{nodes[it].info}
        }else nodes.singleOrNull{it.info==bound}?.info
        if(container==null)return
        val action=stremioForward.firstOrNull{supports(container,it)}?:return
        run.watchScrollContainer=container
        check.watchScrolls++
        if(act(t,container,action)){
            run.watchViewportBeforeScroll=viewport
            t.waitUntil=now+550L
        }
    }

    private fun stremioStreams(nodes:List<Node>,t:Task,hasHeading:Boolean):List<StremioStream>{
        val children=nodes.indices.groupBy{nodes[it].parent}
        val candidates=nodes.indices.mapNotNull{index->
            val node=nodes[index]
            if(node.parent==null||!node.safe||node.info.isEditable||!node.info.isClickable||node.info.isScrollable||
                !supports(node.info,AccessibilityNodeInfo.ACTION_CLICK)||!eligible(node.info,t.target))return@mapNotNull null
            val branch=smallBranch(index,children)?:return@mapNotNull null
            val labels=branch.flatMap{nodes[it].labels}
            if(labels.any{MediaRules.normalized(it) in setOf("trailer","watch trailer","play trailer")})return@mapNotNull null
            val rank=StremioEpisodeRules.streamRank(labels)?:return@mapNotNull null
            if(!hasHeading&&rank.seeds==null)return@mapNotNull null
            StremioStream(index,StremioStreamScan.Card(StremioEpisodeRules.streamKey(labels),rank))
        }
        val ancestors=candidates.flatMap{generateSequence(nodes[it.index].parent){i->nodes[i].parent}.toList()}.toSet()
        return candidates.filter{it.index !in ancestors}
    }

    private fun streamScrollContainer(nodes:List<Node>,streams:List<StremioStream>,headingAnchors:List<Int>):Int?{
        fun commonContainer(anchors:List<Int>):Int?{
            val paths=anchors.map{anchor->generateSequence(nodes[anchor].parent){nodes[it].parent}.toList()}
            return paths.firstOrNull().orEmpty().firstOrNull{index->
                val node=nodes[index]
                node.safe&&!node.info.isEditable&&node.info.isEnabled&&paths.all{index in it}&&
                    (node.info.isScrollable||(stremioForward+stremioBackward).any{supports(node.info,it)})
            }
        }
        val cardAnchors=streams.map{it.index}
        return commonContainer(headingAnchors+cardAnchors) ?: commonContainer(cardAnchors)
    }

    private fun inStreamContainer(nodes:List<Node>,index:Int,container:Int):Boolean =
        generateSequence(nodes[index].parent){nodes[it].parent}.any{it==container}

    private fun scanStremioStreams(t:Task,run:StremioAttempt,nodes:List<Node>,streams:List<StremioStream>,
                                   headingAnchors:List<Int>,now:Long){
        val check=run.check
        val scan=requireNotNull(run.streamScan)
        check.stopAt="scan-streams"
        if(now-run.streamScanStarted>=stremioScanTimeoutMs){
            val noScrollAction=check.streamScan=="scroll-actions-unavailable"
            if(!noScrollAction){
                check.streamScan="incomplete"
                check.streamSelectionIssue="scan-time-budget"
            }
            cancelTask(if(noScrollAction)"Stremio exposed a scroll container without usable scroll actions."
                else "Stremio's stream list could not be compared within the scan limit.")
            return
        }
        val boundContainer=run.scrollContainer
        val containerIndex=if(boundContainer==null)streamScrollContainer(nodes,streams,headingAnchors) else
            nodes.indices.singleOrNull{nodes[it].info==boundContainer}
        val containerNode=containerIndex?.let{nodes[it]}
        if(boundContainer!=null&&(containerNode==null||!containerNode.safe||containerNode.info.isEditable||
                !eligible(containerNode.info,t.target))){
            check.streamScan="incomplete"
            cancelTask("Stremio changed the stream list during the comparison.")
            return
        }
        val container=containerNode?.info
        run.scrollContainer=container
        check.streamContainerSeen=check.streamContainerSeen||container!=null
        val visibleStreams=if(containerIndex==null)streams else
            streams.filter{inStreamContainer(nodes,it.index,containerIndex)}
        val forward=container?.let{node->stremioForward.firstOrNull{supports(node,it)}}
        val backward=container?.let{node->stremioBackward.firstOrNull{supports(node,it)}}
        if(container!=null&&forward==null&&backward==null&&container.isScrollable){
            check.streamScan="scroll-actions-unavailable"
            return
        }
        if(container==null&&visibleStreams.isEmpty())return
        val bounds=Rect()
        val rows=if(containerIndex==null)emptyList() else nodes.indices
            .filter{inStreamContainer(nodes,it,containerIndex)}
            .map{index->
                val node=nodes[index]
                node.info.getBoundsInScreen(bounds)
                "${bounds.flattenToString()}|${StremioEpisodeRules.streamKey(node.labels)}"
            }
        val step=scan.next(visibleStreams.map{it.card},StremioStreamScan.Viewport(rows,forward!=null,backward!=null))
        check.streamPageChanges=scan.pageChanges
        check.lowerRankChangesOnReturn=scan.lowerRankChanges
        check.streamComparison=scan.comparison
        if(scan.complete)check.streamScan=if(container==null)"visible-only" else "complete"
        when(step){
            StremioStreamScan.Step.Wait->{
                if(run.streamScrollPendingAt!=0L&&now-run.streamScrollPendingAt>=stremioViewportTimeoutMs){
                    check.streamScan="incomplete"
                    check.streamSelectionIssue="viewport-did-not-change"
                    cancelTask("Stremio accepted a scroll but Android did not expose a changed viewport.")
                }
            }
            StremioStreamScan.Step.Forward,StremioStreamScan.Step.Backward->{
                if(check.streamScrolls>=stremioMaxScrolls){
                    check.streamScan="incomplete"
                    check.streamSelectionIssue="scroll-count-budget"
                    cancelTask("Stremio's stream list exceeded the bounded scroll count.")
                    return
                }
                check.stopAt=if(step==StremioStreamScan.Step.Forward)"scroll-streams-forward" else "scroll-streams-backward"
                val action=requireNotNull(if(step==StremioStreamScan.Step.Forward)forward else backward)
                check.streamScrolls++
                if(act(t,requireNotNull(container),action)){
                    check.streamScrollsAccepted++
                    if(step==StremioStreamScan.Step.Forward)check.streamForwardAccepted++ else check.streamBackwardAccepted++
                    run.streamScrollPendingAt=now
                    // The next poll is 650 ms away. Re-observe then and wait if the viewport has not changed.
                    t.waitUntil=now+550L
                }
            }
            StremioStreamScan.Step.Unresolved->{
                check.streamSelectionIssue=scan.issue?.name?.lowercase()?.replace('_','-')
                val message=when(scan.issue){
                    StremioStreamScan.Issue.RESOLUTION_UNAVAILABLE->"Stremio did not expose a stream with a reported resolution."
                    StremioStreamScan.Issue.SEED_COUNTS_UNAVAILABLE->"Stremio did not report seed counts for the streams at the highest resolution."
                    StremioStreamScan.Issue.SEED_COUNT_TIE->"More than one Stremio stream shared the highest reported resolution and seed count."
                    StremioStreamScan.Issue.NEW_CONTENDER->"Stremio exposed a new contender while returning to the highest-ranked stream. The selection remains unverified."
                    else->"Stremio did not expose a unique highest-ranked stream we could select."
                }
                cancelTask(message)
            }
            is StremioStreamScan.Step.Play->{
                check.uniqueRankedStream=true
                val stream=visibleStreams.single{it.card.key==step.key}
                t.fingerprint=fingerprint(nodes)
                check.stopAt="select-stream"
                check.streamClickAttempted=true
                if(act(t,nodes[stream.index].info,AccessibilityNodeInfo.ACTION_CLICK)){
                    run.chosenStream=stream.card.rank
                    check.selectedRank=stream.card.rank
                    check.streamClickAccepted=true
                    move(t,Stage.STREMIO_PLAYER,"stream selected. Checking playback.",1800)
                }
            }
        }
    }

    private fun hiddenStremio(tree:List<Node>)=tree.size in 1..8&&tree.all{
        it.safe&&it.labels.isEmpty()&&!it.info.isClickable&&!it.info.isEditable&&!it.info.isScrollable
    }
    internal fun leavePlayer(target:PlaybackTarget,allowed:()->Boolean):Boolean=runCatching{
        if(!allowed()||target.packageName!="com.stremio.twod"||playerJob!=null||task!=null||playback!=null)return false
        clearCache()
        val root=getRootInActiveWindow(0)?:return false
        if(root.packageName?.toString()!=target.packageName||root.windowId!=target.windowId)return false
        val nodes=collect(root,target.packageName)
        if(!hiddenStremio(nodes)&&StremioPlayer.clock(nodes.filter{it.safe}.flatMap{it.labels})==null)return false
        allowed()&&activePlaybackTarget()==target&&performGlobalAction(GLOBAL_ACTION_BACK)
    }.getOrDefault(false)

    private fun setTime(t:Task,nodes:List<Node>,clock:StremioPlayer.Clock,position:Int):Boolean{
        val action=AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_PROGRESS.id
        val slider=nodes.singleOrNull{n->
            val range=n.info.rangeInfo
            n.safe&&range!=null&&!n.info.isEditable&&supports(n.info,action)&&
                StremioPlayer.slider(range.min,range.max,range.current,clock,position)!=null
        }?:return false
        val range=slider.info.rangeInfo?:return false
        val value=StremioPlayer.slider(range.min,range.max,range.current,clock,position)?:return false
        return act(t,slider.info,action,Bundle().apply{putFloat(AccessibilityNodeInfo.ACTION_ARGUMENT_PROGRESS_VALUE,value)})
    }

    private fun advanceSeek(t:Task,nodes:List<Node>,now:Long){
        val identity=t.request.identity
        val root=nodes.first().info
        if(identity==null||t.target!="com.stremio.twod"||t.request.contextWindow!=root.windowId||
            now-t.stageAt>9000L){
            cancelTask("I couldn't verify the active Stremio player and its position.");return
        }
        if(t.seekReveals<3&&hiddenStremio(nodes)&&guard(t,root)){
            val fresh=getRootInActiveWindow(0)?:return
            if(fresh.packageName?.toString()!=t.target||fresh.windowId!=root.windowId||
                !hiddenStremio(collect(fresh,t.target))||!guard(t,fresh))return
            t.actions++
            val direction=if(t.seekReveals++%2==0)GLOBAL_ACTION_DPAD_DOWN else GLOBAL_ACTION_DPAD_UP
            val accepted=performGlobalAction(direction)
            android.util.Log.i("QuestContinuous","check reveal="+accepted+" count="+t.seekReveals)
            t.waitUntil=now+900L
            return
        }
        val labels=nodes.filter{it.safe&&!it.info.isEditable}.flatMap{it.labels}
        val matches=if(identity.episode==null)StremioPlayer.matchesMovie(labels,identity.series)
            else StremioPlayer.matches(labels,identity.series,identity.episode)
        val clock=StremioPlayer.clock(labels,matches)
        val state="check controls="+nodes.size+" clock="+(clock!=null)
        if(t.playerState!=state){
            android.util.Log.i("QuestContinuous",state)
            t.playerState=state
        }
        if(clock==null)return
        if(!matches){cancelTask("The episode or movie changed. I left playback alone.");return}
        val delta=t.request.seekSeconds?:return
        if(delta==0){
            android.util.Log.i("QuestContinuous","verified_clock slider="+nodes.any{it.info.rangeInfo!=null&&supports(it.info,AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_PROGRESS.id)})
            cancelTask("Verified playback position.",clock=clock);return
        }
        val wanted=t.seekTarget
        if(wanted==null){
            val position=(clock.position+delta).coerceIn(0,clock.duration-1)
            t.seekTarget=position
            if(!setTime(t,nodes,clock,position)&&task===t)cancelTask("Stremio didn't expose a usable seek control.")
        }else if(clock.position in wanted-1..wanted+3){
            cancelTask("Stremio's clock now shows "+clock.position+" seconds.",clock=clock)
        }
    }

    private class Grid(val target:String,val window:Int,val titles:List<String>,val identities:List<Pair<String,String>>,val query:String,val owner:String?,val epoch:Long,val thread:String,val time:Long,var selected:String?=null)
    private var gridMemory:Grid?=null
    internal fun checkedTitlePick():MediaConversation.Pick?{
        val g=gridMemory?:return null
        val target=activePlaybackTarget()?:return null
        if(target.app!=MediaApp.YOUTUBE||target.packageName!=g.target||target.windowId!=g.window||
            g.selected!=g.titles.firstOrNull()||g.owner!=AssistantSession.account?.id||
            g.epoch!=AssistantSession.nativePermissionEpoch||g.thread!=AssistantSession.activeThreadId()||
            SystemClock.elapsedRealtime()-g.time !in 0..600_000L)return null
        return MediaConversation.testTitlePick(g.titles,1)
    }
    private fun sameGrid(t:Task,nodes:List<Node>,titles:List<String>):Boolean {
        val g=gridMemory?:return false
        return g.owner==AssistantSession.account?.id&&g.target==t.target&&nodes.first().info.windowId==g.window&&t.request.contextWindow==g.window&&
            g.epoch==AssistantSession.nativePermissionEpoch&&g.thread==AssistantSession.activeThreadId()&&
            SystemClock.elapsedRealtime()-g.time in 0..600_000L&&titles.isNotEmpty()&&titles==g.titles
    }
    private fun advance(t:Task,nodes:List<Node>,now:Long){
        when(t.stage){
            Stage.SEEK->advanceSeek(t,nodes,now)
            Stage.SEARCH->{
                if(editor(nodes,t)!=null){move(t,Stage.ENTER,"search field found.",0);return}
                val namedButtons=nodes.filter{node->node.safe&&!node.info.isEditable&&
                    (node.labels.any(MediaRules::searchButton)||
                        t.request.app==MediaApp.STREMIO&&node.labels.isEmpty()&&MediaRules.stremioSearchButtonId(node.id))}
                val candidates=namedButtons.mapNotNull{clickTarget(it,t.target)}.distinct()
                val button=candidates.singleOrNull()
                if(button!=null&&act(t,button,AccessibilityNodeInfo.ACTION_CLICK)){
                    t.openedSearch=true;move(t,Stage.ENTER,"search opened.")
                }else if(button==null&&t.target=="com.google.android.apps.youtube.vr.oculus"&&!t.backedOut&&
                    now-t.searchWindowAt>=1200L&&nodes.any{it.safe&&it.id.endsWith("/player_ui_container")}&&
                    guard(t,nodes.first().info)){
                    t.backedOut=true
                    t.actions++
                    if(!performGlobalAction(GLOBAL_ACTION_BACK))cancelTask("YouTube did not accept Back.")
                    else t.waitUntil=now+850L
                }else if(button==null&&now-t.searchWindowAt>=20_000L){
                    val detail=if(candidates.isEmpty())"Android exposed no usable Search field or button."
                        else "Android exposed more than one Search button."
                    val capabilities=" Editable nodes: "+nodes.count{it.info.isEditable}+
                        ". Search-labelled or Search-ID nodes: "+namedButtons.size+"."
                    cancelTask(t.request.app.title+" became active. "+detail+capabilities)
                }
            }
            Stage.ENTER->{
                val field=editor(nodes,t)?:return
                if(field.info.text?.toString()==t.request.query){move(t,Stage.SUBMIT,"query present.",0);return}
                val args=Bundle().apply{putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,t.request.query)}
                if(act(t,field.info,AccessibilityNodeInfo.ACTION_SET_TEXT,args))
                    move(t,Stage.SUBMIT,"search text entered.")
            }
            Stage.SUBMIT->{
                val field=editor(nodes,t)
                if(field!=null&&field.info.text?.toString()!=t.request.query){
                    if(now-t.stageAt>8_000L)cancelTask("Android did not confirm the search text in the active field.")
                    return
                }
                if(now-t.stageAt>=1400L&&matchingResults(nodes,t).isNotEmpty()){
                    t.searchObserved=true
                    move(t,Stage.RESULT,"matching search results visible.",0);return
                }
                val enter=AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id
                if(field!=null&&field.info.isFocused&&supports(field.info,enter)){
                    if(act(t,field.info,enter))move(t,Stage.RESULT,"search submitted.",1200)
                    return
                }
                if(t.request.app==MediaApp.YOUTUBE&&now-t.stageAt<1400L)return
                val button=unique(nodes.filter{node->node.safe&&!node.info.isEditable&&
                    !MediaRules.suggestion(node.id)&&node.labels.any{MediaRules.submitSearchButton(it,t.request.query)}},t)
                if(field!=null&&button!=null){
                    if(act(t,button,AccessibilityNodeInfo.ACTION_CLICK))move(t,Stage.RESULT,"search submitted.",1200)
                    return
                }
                // Android can expose IME Enter only when the search editor has input focus.
                if(field!=null&&!field.info.isFocused&&!t.searchFocusRequested&&
                    MediaRules.searchField(field.hint+" "+field.description,field.id)&&
                    supports(field.info,AccessibilityNodeInfo.ACTION_FOCUS)){
                    t.searchFocusRequested=true
                    if(act(t,field.info,AccessibilityNodeInfo.ACTION_FOCUS))
                        t.status("Media navigation: checking the focused search field for Submit.")
                    return
                }
                if(now-t.stageAt>8_000L){
                    val state=when{
                        field==null -> "Android no longer exposed the search field."
                        field.info.isFocused -> "The search field was focused without a unique submit action."
                        else -> "The search field did not have input focus or a unique submit action."
                    }
                    cancelTask("Search text entered. "+state+" No matching result was verified.")
                }
            }
            Stage.RESULT->{
                if(!verifyLinkedSearch(t,nodes,now))return
                val pick=t.request.pick
                if(pick!=null){
                    val view=youtubeUi(nodes)
                    if(!t.backedOut&&!pick.back&&!pick.another&&t.target==vr&&
                        nodes.first().info.windowId==t.request.contextWindow){
                        val page=view.browse()
                        if(page!=null){
                            val index=pick.index?:MediaConversation.choose(page.videos.map{it.title},pick)
                                ?:return cancelTask("I couldn't identify a unique visible video by that title.")
                            val live=ListRun(YouTubeBrowse.Play(index+1))
                            t.listRun=live
                            advanceList(t,live,nodes,now)
                            return
                        }
                    }
                    val grid=view.grid()
                    val g=gridMemory
                    val shape="return_grid="+grid.size+" back="+t.backedOut+" owner="+(g!=null&&sameGrid(t,nodes,g.titles))+
                        " player="+(g?.selected?.let{view.samePlayer(it)}==true)+" ordered="+(g?.titles==grid.map{it.title})
                    if(t.playerState!=shape){android.util.Log.i("QuestYouTube",shape);t.playerState=shape}
                    if(g==null||!sameGrid(t,nodes,g.titles)){
                        cancelTask("Which YouTube search should I use?");return
                    }
                    if(grid.isEmpty()){
                        if(t.backedOut){
                            if(now-t.waitUntil>4000L)cancelTask("I couldn't verify the previous results.")
                            return
                        }
                        val previous=g.selected
                        if(previous==null||!view.samePlayer(previous)||t.target!=vr||view.playerAdVisible()||nodes.none{it.safe&&it.id.endsWith("/player_ui_container")}||
                            !guard(t,nodes.first().info)){
                            cancelTask("I couldn't identify the YouTube player.");return
                        }
                        val root=getRootInActiveWindow(0)
                        if(root==null||root.windowId!=g.window||root.packageName?.toString()!=vr){
                            cancelTask("The YouTube window changed.");return
                        }
                        val fresh=collect(root,vr)
                        if(!youtubeUi(fresh).samePlayer(previous)||fresh.none{it.safe&&it.id.endsWith("/player_ui_container")}||youtubeUi(fresh).playerAdVisible()||
                            !guard(t,fresh.first().info)){cancelTask("The player changed.");return}
                        t.backedOut=true
                        t.actions++
                        if(!performGlobalAction(GLOBAL_ACTION_BACK))cancelTask("YouTube declined Back.")
                        else t.waitUntil=now+450L
                        return
                    }
                    fun matchesSaved(snapshot:YouTubeUi)=if(g.query.isNotEmpty())snapshot.searchMatches(g.query)
                        else snapshot.browse()?.let{it.results&&it.identities==g.identities}==true
                    if(pick.back){
                        if(sameGrid(t,nodes,grid.map{it.title})&&matchesSaved(view))
                            cancelTask("Your search results are visible.",MediaEvidence.MATCHING_RESULTS)
                        else cancelTask("The results changed. Please name the video.")
                        return
                    }
                    val desired=if(pick.another){
                        val last=g.titles.indexOf(g.selected)
                        if(last<0||g.titles.size<2){cancelTask("Which video should I play?");return}
                        MediaConversation.Pick(index=(last+1)%g.titles.size)
                    }else pick
                    val identities=grid.map(view::identity)
                    val i=MediaConversation.restore(g.identities,identities,desired)
                    if(!matchesSaved(view)||i==null){
                        if(t.backedOut&&now-t.waitUntil<2800L)return
                        cancelTask("The results changed or that video wasn't unique. Search again or name the exact video.")
                        return
                    }
                    val current=getRootInActiveWindow(0)
                    if(current==null||current.windowId!=t.request.contextWindow||current.packageName?.toString()!=t.target){
                        cancelTask("The YouTube window changed.");return
                    }
                    val fresh=collect(current,t.target)
                    val currentView=youtubeUi(fresh)
                    val cards=currentView.grid()
                    if(!sameGrid(t,fresh,g.titles)||!matchesSaved(currentView)||cards.map(currentView::identity)!=identities){cancelTask("The YouTube results changed.");return}
                    t.searchObserved=true
                    t.fingerprint=fingerprint(fresh)
                    if(act(t,fresh[requireNotNull(cards[i].click)].info,AccessibilityNodeInfo.ACTION_CLICK)){
                        t.selected=true
                        t.selectedTitle=cards[i].title
                        move(t,Stage.PLAYER,"selected video. Checking playback.",300L)
                    }
                    return
                }
                val matches=matchingResults(nodes,t)
                if(t.request.app==MediaApp.YOUTUBE&&!t.request.play){
                    val view=youtubeUi(nodes)
                    val cards=view.grid()
                    if(cards.isNotEmpty()&&view.searchMatches(t.request.query)){
                        gridMemory=Grid(t.target,nodes.first().info.windowId,cards.map{it.title},cards.map(view::identity),t.request.query,AssistantSession.account?.id,
                            AssistantSession.nativePermissionEpoch,AssistantSession.activeThreadId(),now)
                        t.searchObserved=true
                        android.util.Log.i("QuestContinuous","results="+cards.size)
                        cancelTask("Found "+cards.size+(if(cards.size==1)" video." else " videos."),MediaEvidence.MATCHING_RESULTS)
                        return
                    }
                    // A stable grid can accept a fresh choice even when no single
                    // title contains the entire query. Don't claim a search match.
                    val visible=view.browse()?.takeIf{it.results}?.identities
                    if(visible!=null&&visible==t.observedResults&&now-t.stageAt>=2500L){
                        cancelTask("I see "+visible.size+(if(visible.size==1)" video." else " videos.")+
                            " I couldn't confirm the search. You can choose by number.")
                        return
                    }
                    t.observedResults=visible
                }
                if(t.request.youtube!=null&&!t.youtubeCardsLogged&&now-t.stageAt>=2000L){
                    val cards=nodes.count{n->n.labels.any{it.endsWith("play video",true)}}
                    android.util.Log.i("QuestYouTube","cards="+cards+" matched="+matches.size)
                    t.youtubeCardsLogged=true
                }
                if(matches.isNotEmpty())t.searchObserved=true
                if(!t.request.play){
                    if(matches.isNotEmpty()&&(t.request.app!=MediaApp.YOUTUBE||youtubeUi(nodes).grid().isEmpty()))cancelTask("Search completed. Matching results are visible in "+t.request.app.title+".",MediaEvidence.MATCHING_RESULTS)
                    else if(now-t.stageAt>15_000L)cancelTask(if(t.linkedQueryObserved)
                        "Stremio opened Search with the requested query. No exact title match could be verified."
                    else "Search was submitted; matching results could not be independently verified.")
                    return
                }
                val selected=if(t.request.topic)matches.firstOrNull{it.control!=null} else matches.singleOrNull()
                val control=selected?.control
                if(selected==null||control==null){
                    if(now-t.stageAt>15_000L)cancelTask(when{
                        !t.request.topic&&matches.size>1 -> "More than one matching result. Choose a specific title in the app."
                        matches.isNotEmpty() -> "Matching videos are visible. Android exposed no safe control for opening one."
                        t.searchObserved -> "Matching results disappeared before a video could be selected."
                        else -> "Search was submitted, but Android did not expose a verifiable matching result."
                    })
                    return
                }
                t.fingerprint=fingerprint(nodes)
                if(act(t,control,AccessibilityNodeInfo.ACTION_CLICK)){
                    t.selected=true
                    t.selectedTitle=selected.title
                    move(t,Stage.PLAYER,"matching result selected.",if(t.request.app==MediaApp.YOUTUBE)300L else 1700L)
                }
            }
            Stage.STREMIO_ORDER,Stage.STREMIO_EPISODE,Stage.STREMIO_PLAYER -> advanceStremio(t,nodes,now)
            Stage.PLAYER,Stage.VERIFY->{
                val changed=fingerprint(nodes)!=t.fingerprint
                val isYouTube=t.request.app==MediaApp.YOUTUBE
                val youtube=if(isYouTube)youtubeUi(nodes) else null
                val pausedControl=nodes.indices.any{i->
                    val n=nodes[i]
                    youtube?.inEngagementPanel(i)!=true&&n.safe&&n.info.isEnabled&&n.labels.any(MediaRules::pauseButton)&&clickTarget(n,t.target)!=null
                }
                val titlePresent=if(t.listRun!=null)youtube?.playerHeading()==MediaRules.normalized(t.selectedTitle)
                    else if(youtube!=null)youtube.hasSelectedTitle(t.selectedTitle)
                    else nodes.any{n->!n.info.isEditable&&n.safe&&n.labels.any{MediaRules.matches(t.request,it)||it==t.selectedTitle}}
                if(youtube!=null){
                    if(t.adWindow==null&&youtube.playerAdVisible()&&youtube.samePlayer(t.selectedTitle))
                        t.adWindow=nodes.first().info.windowId
                    val state="player changed="+changed+" title="+titlePresent+" pause="+pausedControl+
                        " hidden="+(youtube.hiddenPlayerReveal()!=null)+" revealed="+t.playerRevealRequested+
                        " nodes="+nodes.size+" "+youtube.titleState(t.selectedTitle)+" shape="+youtube.controlShape()+
                        if(youtube.playerAdVisible())" "+youtube.skipState(t.selectedTitle,t.adWindow==nodes.first().info.windowId) else ""
                    if(t.playerState!=state){
                        android.util.Log.i("QuestYouTube",state)
                        t.playerState=state
                    }
                }
                if(youtube!=null&&youtube.playerAdVisible()){
                    // The underlying title and Pause may belong to different content.
                    // Only the explicit Skip action can be used. Never interact with the ad itself.
                    val window=nodes.first().info.windowId
                    if(AssistantSession.autoSkipAds&&t.target==vr&&t.adWindow==window&&
                        t.selected&&t.selectedTitle.isNotBlank()&&t.actions<7){
                        val result=skip(nodes,youtube,t.selectedTitle,window,selection=true){
                            task===t&&t.permitted()&&adControlsAllowed()&&SystemClock.elapsedRealtime()<t.deadline
                        }
                        if(result!=null){
                            t.skipResult=result
                            t.actions++
                        }
                    }
                    if(t.adSince==0L){
                        t.adSince=now
                        t.status("Waiting for the YouTube ad to finish…")
                    }
                    if(now-t.adSince>=90_000L)cancelTask("YouTube is still showing an ad. I couldn't verify the video.")
                    else {t.afterAd=now;t.waitUntil=now+650L}
                    return
                }
                if(t.afterAd!=0L){
                    t.stageAt=now
                    t.afterAd=0L
                    t.playerRevealRequested=false
                    t.waitUntil=now+500L
                    return
                }
                if(changed&&pausedControl&&(!isYouTube||titlePresent)){
                    val window=nodes.first().info.windowId
                    val watch=isYouTube&&t.target==vr&&t.permitted()&&allowedAds()
                    if(isYouTube)adGate.content(window)
                    if(t.skipResult==true)android.util.Log.i("QuestYouTube","skip_returned=true")
                    cancelTask("The requested result was selected and the player now exposes a Pause control. Playback appears to have started.",
                        MediaEvidence.PLAYER_CONTROL,PlaybackTarget(t.request.app,t.target,window))
                    if(watch&&task==null)armAds(t,window)
                    return
                }
                if(changed&&t.selected&&t.target=="com.google.android.apps.youtube.vr.oculus"&&
                    youtube?.canRevealPlayer(now-t.stageAt,t.playerRevealRequested)==true){
                    val root=taskRoot(t)
                    if(root!=null&&root.packageName?.toString()==t.target&&root.windowId==nodes.first().info.windowId){
                        val fresh=collect(root,t.target)
                        val reveal=youtubeUi(fresh).hiddenPlayerReveal()
                        if(reveal!=null){
                            t.playerRevealRequested=true
                            if(act(t,fresh[reveal].info,AccessibilityNodeInfo.ACTION_CLICK)){
                                t.waitUntil=now+350
                                t.status("Media navigation: checking the revealed player controls.")
                            }
                            return
                        }
                    }
                }
                if(t.stage==Stage.PLAYER&&changed&&(!isYouTube||now-t.stageAt>=1700L)){
                    val play=if(titlePresent)unique(nodes.filter{it.safe&&it.labels.any(MediaRules::playButton)},t) else null
                    if(play!=null&&act(t,play,AccessibilityNodeInfo.ACTION_CLICK)){
                        move(t,Stage.VERIFY,"Play requested; checking player state.",if(isYouTube)300L else 1600L);return
                    }
                }
                if(now-t.stageAt>15_000L)cancelTask(if(t.stage==Stage.VERIFY)"Play was requested, but playback could not be independently verified." else "The matching result was opened, but a safe Play control or playback state was not exposed. Continue in the app.")
            }
        }
    }
}
