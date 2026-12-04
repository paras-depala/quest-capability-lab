package dev.quest.assistant

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

/** Process-local rendezvous. Only explicit, locally approved media requests arm
 * the service. No background reading, screenshots, arbitrary gestures or model input. */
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
    fun start(request:MediaRequest,target:String,permitted:()->Boolean,status:(String)->Unit,
              complete:(MediaOutcome)->Unit):Boolean =
        service?.begin(request,target,permitted,status,complete)==true
    fun launchAcceptanceApp(probe:AcceptanceMediaChecks.Probe,target:AppTarget):ActionResult =
        service?.launchAcceptanceApp(probe,target)
            ?:ActionResult("unavailable","Media accessibility access ended before launch.")
    fun showAcceptanceResults(){service?.showAcceptanceResults()}
    fun discoverStremio(target:AppTarget,allowed:()->Boolean,finished:(String,String,Boolean)->Unit):Boolean =
        service?.beginStremioDiscovery(target,allowed,finished)==true
    fun playbackTarget():PlaybackTarget?=service?.activePlaybackTarget()
    fun playback(control:PlaybackControl,target:PlaybackTarget,permitted:()->Boolean,complete:(MediaOutcome)->Unit):Boolean =
        service?.beginPlayback(control,target,permitted,complete)==true
    fun stop(reason:String="Media navigation stopped by you."){service?.cancelTask(reason)}
    fun stopByUser(){service?.cancelByUser()}
    fun markLaunchAccepted(){service?.markLaunchAccepted()}
    fun openStremioSearch(request:MediaRequest,target:AppTarget):Boolean =
        service?.openStremioSearch(request,target)==true
}

/** Android's OS-approved accessibility service. Only the selected native media
 * app's active-window nodes are read, and only for a bounded task. */
class MediaNavigationService:AccessibilityService(){
    private enum class Stage{SEARCH,ENTER,SUBMIT,RESULT,PLAYER,VERIFY}
    private data class Task(
        val request:MediaRequest,val target:String,val permitted:()->Boolean,
        val status:(String)->Unit,val complete:(MediaOutcome)->Unit,val deadline:Long,
        var stage:Stage=Stage.SEARCH,var stageAt:Long=SystemClock.elapsedRealtime(),
        var actions:Int=0,var activeSeen:Boolean=false,var missingSince:Long=0L,
        var openedSearch:Boolean=false,var selected:Boolean=false,var fingerprint:Int=0,
        var waitUntil:Long=0L,var selectedTitle:String="",var launchAccepted:Boolean=false,
        var promptSeenAt:Long=0L,var promptCloseAt:Long=0L,var promptClosed:Boolean=false,
        var promptNeedsManualClose:Boolean=false,var searchWindowAt:Long=0L,
        var searchFocusRequested:Boolean=false,var searchObserved:Boolean=false,
        var stremioLinkDispatched:Boolean=false,var linkedQueryObserved:Boolean=false
    )
    private data class PlaybackTask(
        val control:PlaybackControl,val app:MediaApp,val target:String,val window:Int,
        val permitted:()->Boolean,val complete:(MediaOutcome)->Unit,val deadline:Long,
        var dispatched:Boolean=false
    )
    private data class Node(val info:AccessibilityNodeInfo,val text:String,val description:String,val hint:String,val id:String,val parent:Int?){
        val label get()=text.ifBlank{description}.ifBlank{hint}
        val labels get()=listOf(text,description,hint).filter{it.isNotBlank()}
        val safe get()=!info.isPassword&&!MediaRules.unsafe(labels.joinToString(" "),id)
    }
    private data class PendingNode(val info:AccessibilityNodeInfo,val depth:Int,val parent:Int?)
    private data class SearchMatch(val title:String,val control:AccessibilityNodeInfo?)
    private val ui=Handler(Looper.getMainLooper())
    private var task:Task?=null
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
            info.flags=AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS
            info.notificationTimeout=150L
            serviceInfo=info
        }
    }
    internal fun begin(request:MediaRequest,target:String,permitted:()->Boolean,status:(String)->Unit,
                       complete:(MediaOutcome)->Unit):Boolean{
        if(task!=null||playback!=null||stremioDiscovery.active||target !in request.app.packages||!permitted())return false
        task=Task(request,target,permitted,status,complete,SystemClock.elapsedRealtime()+75_000L)
        filter(target)
        status("Media navigation: waiting for "+request.app.title+" to become active.")
        ui.postDelayed(tick,900L)
        return true
    }
    internal fun beginStremioDiscovery(target:AppTarget,allowed:()->Boolean,finished:(String,String,Boolean)->Unit):Boolean{
        if(task!=null||playback!=null||stremioDiscovery.active)return false
        val started=stremioDiscovery.start(target,allowed){report,status,show->
            filter(null)
            finished(report,status,show)
        }
        if(started)filter(target.packageName)
        return started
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
    internal fun cancelTask(reason:String,evidence:MediaEvidence=MediaEvidence.UNVERIFIED,player:PlaybackTarget?=null){
        stremioDiscovery.cancel(reason)
        playback?.let{p->finishPlayback(p,reason+if(p.dispatched)" Android accepted the playback command before stopping." else "",evidence)}
        val t=task?:return
        task=null;ui.removeCallbacks(tick);filter(null)
        HeadsetAcceptance.noteMedia(t.request,evidence)
        t.complete(MediaOutcome(reason,evidence,player,t.searchObserved))
    }
    internal fun markLaunchAccepted(){task?.launchAccepted=true}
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
        stremioDiscovery.cancel("Stremio discovery stopped by you. Partial results were saved.")
        playback?.let{p->
            HeadsetAcceptance.note(HeadsetAcceptance.Signal.MEDIA_STOPPED)
            finishPlayback(p,if(p.dispatched)"Stopped checking playback. Android accepted "+p.control.title+" before Stop."
                else "Playback command stopped.",MediaEvidence.STOPPED)
        }
        val t=task?:return
        val evidence=when {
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
    internal fun activePlaybackTarget():PlaybackTarget?=runCatching{
        val root=getRootInActiveWindow(0)?:return null
        val target=root.packageName?.toString()?:return null
        val app=MediaApp.entries.firstOrNull{target in it.packages}?:return null
        PlaybackTarget(app,target,root.windowId)
    }.getOrNull()
    internal fun beginPlayback(control:PlaybackControl,target:PlaybackTarget,permitted:()->Boolean,complete:(MediaOutcome)->Unit):Boolean{
        if(task!=null||playback!=null||stremioDiscovery.active||!permitted())return false
        try {
            val root=getRootInActiveWindow(0)
            val app=target.app
            if(root==null||root.packageName?.toString()!=target.packageName||root.windowId!=target.windowId||
                target.packageName !in app.packages){
                complete(MediaOutcome("The approved "+app.title+" player changed before "+control.title+".",MediaEvidence.INTERRUPTED))
                return true
            }
            val p=PlaybackTask(control,app,target.packageName,target.windowId,permitted,complete,SystemClock.elapsedRealtime()+6_000L)
            playback=p
            val nodes=collect(root,target.packageName)
            if(!hasPlayerEvidence(nodes)){
                finishPlayback(p,"The active "+app.title+" window did not expose identifiable player controls.")
                return true
            }
            val available=observedPlaybackControl(nodes,p)
            if(available!=control){
                val detail=if(available!=null)
                    app.title+" already shows "+available.visibleTitle+"."
                else "No unique "+control.title+" control is available in the active "+app.title+" player."
                finishPlayback(p,detail)
                return true
            }
            val current=getRootInActiveWindow(0)
            val fresh=if(isPlaybackWindow(current,p))collect(requireNotNull(current),p.target) else emptyList()
            val button=playbackTarget(fresh,p,control).singleOrNull()
            if(!p.permitted()||!hasPlayerEvidence(fresh)||observedPlaybackControl(fresh,p)!=control||
                button==null||!isPlaybackWindow(getRootInActiveWindow(0),p)){
                finishPlayback(p,"The player, control or permission changed before "+control.title+".")
                return true
            }
            if(!button.performAction(AccessibilityNodeInfo.ACTION_CLICK)){
                finishPlayback(p,"Android rejected "+control.title+" in "+app.title+".")
                return true
            }
            p.dispatched=true
            filter(target.packageName)
            ui.postDelayed(playbackTick,400L)
        }catch(_:Exception){
            val p=playback
            if(p!=null)finishPlayback(p,"The player could not be checked."+if(p.dispatched)" Android accepted "+control.title+"." else "")
            else complete(MediaOutcome("The active player could not be inspected."))
        }
        return true
    }
    private fun hasPlayerEvidence(nodes:List<Node>)=
        nodes.none{it.info.isPassword||it.info.isEditable&&MediaRules.unsafe(it.hint+" "+it.description,it.id)}&&
            nodes.any{it.safe&&MediaRules.playerEvidence(it.label,it.id)}
    private fun playbackTarget(nodes:List<Node>,p:PlaybackTask,control:PlaybackControl)=nodes
        .filter{n->n.safe&&n.labels.any{MediaRules.playbackButton(it)==control}}
        .mapNotNull{clickTarget(it,p.target)}
        .distinct()
    private fun observedPlaybackControl(nodes:List<Node>,p:PlaybackTask)=MediaRules.uniquePlaybackControl(
        playbackTarget(nodes,p,PlaybackControl.PAUSE).size,playbackTarget(nodes,p,PlaybackControl.RESUME).size)
    private fun isPlaybackWindow(root:AccessibilityNodeInfo?,p:PlaybackTask)=
        root!=null&&root.packageName?.toString()==p.target&&root.windowId==p.window
    private fun finishPlayback(p:PlaybackTask,detail:String,evidence:MediaEvidence=MediaEvidence.UNVERIFIED){
        if(playback!==p)return
        playback=null
        ui.removeCallbacks(playbackTick)
        filter(null)
        p.complete(MediaOutcome(detail,evidence))
    }
    private fun verifyPlayback(){
        val p=playback?:return
        val accepted="Android accepted "+p.control.title+" in "+p.app.title+". "
        if(!p.permitted()||SystemClock.elapsedRealtime()>=p.deadline){
            finishPlayback(p,accepted+"Playback state was not verified.",
                if(!p.permitted())MediaEvidence.INTERRUPTED else MediaEvidence.UNVERIFIED)
            return
        }
        try{
            val root=getRootInActiveWindow(0)
            if(!isPlaybackWindow(root,p)){
                finishPlayback(p,accepted+"The player lost focus before verification.",MediaEvidence.INTERRUPTED)
                return
            }
            val nodes=collect(requireNotNull(root),p.target)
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
        t.stage=stage;t.stageAt=SystemClock.elapsedRealtime();t.waitUntil=t.stageAt+delay
        t.status("Media navigation: "+detail)
    }
    private fun collect(root:AccessibilityNodeInfo,target:String):List<Node>{
        val result=mutableListOf<Node>()
        val queue=java.util.ArrayDeque<PendingNode>()
        queue.add(PendingNode(root,0,null))
        var inspected=0
        while(queue.isNotEmpty()&&inspected<320){
            val (node,depth,parent)=queue.removeFirst();inspected++
            if(node.packageName?.toString()!=target||!node.isVisibleToUser)continue
            // Password fields are detected but their text is never read.
            val password=node.isPassword
            val text=if(password||node.isEditable&&!node.isFocused)"" else node.text?.toString().orEmpty().take(240)
            val description=if(password)"" else node.contentDescription?.toString().orEmpty().take(240)
            val hint=if(password)"" else node.hintText?.toString().orEmpty().take(160)
            val index=result.size
            result.add(Node(node,text,description,hint,node.viewIdResourceName.orEmpty().take(160),parent))
            if(depth<14){
                for(j in 0 until minOf(node.childCount,60)){
                    if(queue.size+inspected>=320)break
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
        if(!eligible(node,t.target))return false
        // Recheck the active app and exact window immediately before any effect.
        val active=getRootInActiveWindow(0)?:return false
        return active.packageName?.toString()==t.target&&active.windowId==node.windowId
    }
    private fun act(t:Task,node:AccessibilityNodeInfo,action:Int,args:Bundle?=null):Boolean{
        if(!guard(t,node)||!supports(node,action)){cancelTask("Media action not dispatched: target, consent or control changed.",MediaEvidence.INTERRUPTED);return false}
        t.actions++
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
        YouTubeUi.Node(n.parent,n.labels+listOf(pane).filter{it.isNotBlank()},n.id,
            info.isClickable&&supports(info,AccessibilityNodeInfo.ACTION_CLICK),
            supports(info,AccessibilityNodeInfo.AccessibilityAction.ACTION_DISMISS.id),
            info.isEnabled,info.isEditable,info.isPassword,info.isScrollable||info.collectionInfo!=null)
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
    private fun step(){
        val t=task?:return
        val now=SystemClock.elapsedRealtime()
        if(!t.permitted()){cancelTask("Media navigation ended: session permission changed.",MediaEvidence.INTERRUPTED);return}
        if(now>=t.deadline){cancelTask("Media navigation timed out at "+t.stage.name.lowercase()+". No further actions were taken.");return}
        try{
            val root=getRootInActiveWindow(0)
            if(root==null||root.packageName?.toString()!=t.target){
                if(t.activeSeen){
                    if(t.missingSince==0L)t.missingSince=now
                    if(now-t.missingSince>2500L){cancelTask("Media navigation stopped because the selected app lost focus.",MediaEvidence.INTERRUPTED);return}
                }else if(now>t.deadline-55_000L){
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
                    if(nodes.isEmpty()){
                        if(t.stage==Stage.SEARCH&&now-t.searchWindowAt>=20_000L)
                            cancelTask(t.request.app.title+" became active, but Android exposed no readable controls.")
                    }else if(!handleYouTubePrompt(t,root.windowId,nodes,now))advance(t,nodes,now)
                }
            }
        }catch(_:Exception){cancelTask("The app interface could not be inspected or controlled. No fallback input was attempted.");return}
        if(task===t)ui.postDelayed(tick,650L)
    }
    private fun advance(t:Task,nodes:List<Node>,now:Long){
        when(t.stage){
            Stage.SEARCH->{
                if(editor(nodes,t)!=null){move(t,Stage.ENTER,"search field found.",0);return}
                val namedButtons=nodes.filter{node->node.safe&&!node.info.isEditable&&
                    (node.labels.any(MediaRules::searchButton)||
                        t.request.app==MediaApp.STREMIO&&node.labels.isEmpty()&&MediaRules.stremioSearchButtonId(node.id))}
                val candidates=namedButtons.mapNotNull{clickTarget(it,t.target)}.distinct()
                val button=candidates.singleOrNull()
                if(button!=null&&act(t,button,AccessibilityNodeInfo.ACTION_CLICK)){
                    t.openedSearch=true;move(t,Stage.ENTER,"search opened.")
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
                val matches=matchingResults(nodes,t)
                if(matches.isNotEmpty())t.searchObserved=true
                if(!t.request.play){
                    if(matches.isNotEmpty())cancelTask("Search completed. Matching results are visible in "+t.request.app.title+".",MediaEvidence.MATCHING_RESULTS)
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
                    move(t,Stage.PLAYER,"matching result selected.",1700)
                }
            }
            Stage.PLAYER,Stage.VERIFY->{
                val changed=fingerprint(nodes)!=t.fingerprint
                val pausedControl=nodes.any{it.safe&&it.info.isEnabled&&it.labels.any(MediaRules::pauseButton)&&clickTarget(it,t.target)!=null}
                val isYouTube=t.request.app==MediaApp.YOUTUBE
                val titlePresent=if(isYouTube)youtubeUi(nodes).hasSelectedTitle(t.selectedTitle)
                    else nodes.any{n->!n.info.isEditable&&n.safe&&n.labels.any{MediaRules.matches(t.request,it)||it==t.selectedTitle}}
                if(changed&&pausedControl&&(!isYouTube||titlePresent)){
                    cancelTask("The requested result was selected and the player now exposes a Pause control. Playback appears to have started.",
                        MediaEvidence.PLAYER_CONTROL,PlaybackTarget(t.request.app,t.target,nodes.first().info.windowId));return
                }
                if(t.stage==Stage.PLAYER&&changed){
                    val play=if(titlePresent)unique(nodes.filter{it.safe&&it.labels.any(MediaRules::playButton)},t) else null
                    if(play!=null&&act(t,play,AccessibilityNodeInfo.ACTION_CLICK)){
                        move(t,Stage.VERIFY,"Play requested; checking player state.",1600);return
                    }
                }
                if(now-t.stageAt>15_000L)cancelTask(if(t.stage==Stage.VERIFY)"Play was requested, but playback could not be independently verified." else "The matching result was opened, but a safe Play control or playback state was not exposed. Continue in the app.")
            }
        }
    }
}
