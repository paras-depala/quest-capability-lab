package dev.quest.assistant

import android.accessibilityservice.AccessibilityService
import android.graphics.Rect
import android.os.Handler
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo as Node

/** One active-window reader and one effect at a time, owned by MediaNavigationService. */
internal class StremioRunner(private val service:MediaNavigationService,private val ui:Handler,
    private val target:PlaybackTarget,private val request:PlayerCommand,private val allowed:()->Boolean,
    private val identity:PlayerIdentity?,paused:Boolean,prior:TrackSpec?,original:Int?,private val binding:(Pair<Int,Int>?)->Unit,private val complete:(MediaOutcome)->Unit){
    private val pkg=target.packageName
    private val version=runCatching{service.packageManager.getPackageInfo(pkg,0).versionName}.getOrNull()
    private val plan=PlayerPlan(request,identity!=null,version=="2.1.5",identity?.series,paused,prior)
    private var active=true
    private var effects=0
    private var window=target.windowId
    private var parent:Int?=original
    private var sawPlayer=false
    private var retried=false
    private var choices=emptyList<TrackSpec>()
    private var surface=""
    private var layout=""
    private var enteredWithAudio=false
    private var observedMenuPause=false
    private var entryClock:StremioPlayer.Clock?=null
    private var settlingChild:Int?=null
    private var settleUntil=0L
    private val started=SystemClock.elapsedRealtime()
    private val deadline=started+when{
        request.other!=null->25000L
        request.op in setOf(PlayerOp.SET,PlayerOp.PICK,PlayerOp.TOP,PlayerOp.BOTTOM)->15000L
        request.op in setOf(PlayerOp.PAUSE,PlayerOp.RESUME)->6500L
        else->5000L
    }
    private val tick=Runnable{step()}
    private data class Snapshot(val id:Int,val view:PlayerView,val refs:List<Node>)
    private fun snapshot():Snapshot?{
        failure="root"
        service.clearCache()
        val root=service.getRootInActiveWindow(0)?:return null
        if(root.packageName?.toString()!=pkg){failure="package";return null}
        failure="tree"
        val boardReceipt=plan.readingDestination&&request.op==PlayerOp.HOME
        val refs=mutableListOf<Node>()
        val tree=mutableListOf<PlayerNode>()
        var visited=0
        fun visit(n:Node,p:Int,depth:Int):Boolean{
            if(depth>22||++visited>350||n.childCount>80||n.packageName?.toString()!=pkg)return false
            if(n.isPassword){failure="protected";return false}
            if(n.isEditable){
                // After the one Home dispatch, count only navigation anchors outside
                // the search field. Never read its value, children or action handles.
                if(boardReceipt&&n.className?.toString()=="android.widget.EditText")return true
                failure="editable";return false
            }
            if(!n.isVisibleToUser)return true
            val labels=listOfNotNull(n.text,n.contentDescription).map{it.toString().take(200)}.filter{it.isNotBlank()}.distinct()
            var text=labels.firstOrNull{it.isNotBlank()}.orEmpty()
            val id=n.viewIdResourceName.orEmpty()
            if(MediaRules.unsafe(labels.joinToString(" "),id)){
                val interactive=n.isClickable||n.isFocusable||n.isLongClickable||n.isScrollable||
                    tree.getOrNull(p)?.click==true||n.childCount!=0||n.className?.toString()!="android.widget.TextView"
                if(labels.size!=1||MediaRules.unsafe("",id)||!PlayerView.inertDescription(text,
                        plan.readingDestination&&request.op==PlayerOp.EPISODES||request.episodeTitle!=null,interactive)){
                    failure="protected";return false
                }
                text=""
            }
            if(boardReceipt){
                val key=MediaRules.normalized(text)
                if(key in setOf("home","board","library","discover","settings","addons","continue watching","playback speed"))
                    tree.add(PlayerNode(text=key))
                for(i in 0 until n.childCount)if(!visit(n.getChild(i,0)?:return false,-1,depth+1))return false
                return true
            }
            val bounds=Rect().also{n.getBoundsInScreen(it)}
            val actions=n.actionList.map{it.id}
            val index=tree.size
            val info=n.collectionItemInfo
            refs.add(n)
            tree.add(PlayerNode(text,p,n.isEnabled&&n.isClickable&&Node.ACTION_CLICK in actions,
                n.isSelected||n.isChecked||info?.isSelected==true,n.isFocused,
                n.isEnabled&&(Node.ACTION_SCROLL_BACKWARD in actions||Node.AccessibilityAction.ACTION_SCROLL_UP.id in actions),
                n.isEnabled&&(Node.ACTION_SCROLL_FORWARD in actions||Node.AccessibilityAction.ACTION_SCROLL_DOWN.id in actions),
                bounds.width(),bounds.height(),n.stateDescription?.toString().orEmpty().take(60),
                n.rangeInfo?.current?.toInt(),n.rangeInfo?.max?.toInt(),focusable=n.isFocusable&&Node.ACTION_FOCUS in actions,
                interactive=n.isClickable||n.isScrollable))
            for(i in 0 until n.childCount){
                val child=n.getChild(i,0)
                if(child==null){failure="child";return false}
                if(!visit(child,index,depth+1))return false
            }
            return true
        }
        if(!visit(root,-1,0))return null
        if(boardReceipt&&tree.isEmpty())tree.add(PlayerNode())
        if(tree.isEmpty()){failure="empty";return null}
        failure="none"
        return Snapshot(root.windowId,PlayerView(tree,request.episodeTitle),refs)
    }
    fun start(){ui.post(tick)}
    fun cancel(reason:String,e:MediaEvidence){
        if(!active)return
        finish(reason,e)
    }
    private fun finish(reason:String,e:MediaEvidence){
        if(!active)return
        active=false;plan.stop();ui.removeCallbacks(tick)
        val note=if(effects>0&&plan.changed&&!plan.selectionReported&&e in setOf(MediaEvidence.UNVERIFIED,MediaEvidence.INTERRUPTED,MediaEvidence.STOPPED))
            " A change may already have been requested." else ""
        android.util.Log.i("QuestContinuous","player_end="+e.name+" effects="+effects+" ms="+(SystemClock.elapsedRealtime()-started)+" reason="+failure+" retry="+retryReason.ifEmpty{"none"})
        val paused=observedMenuPause&&(e in setOf(MediaEvidence.TRACK,MediaEvidence.MENU,MediaEvidence.OPTIONS)||
            e==MediaEvidence.UNVERIFIED&&plan.selectionReported)
        val hint=if(paused)" Playback paused." else ""
        complete(MediaOutcome(reason+note+hint,e,target,clock=entryClock.takeIf{paused},
            subtitle=plan.applied,menuPaused=paused,choices=choices))
    }
    private fun valid()=active&&allowed()&&service.getSystemService(android.os.PowerManager::class.java).isInteractive
    private var failure="none"
    private var retryReason=""
    private var settled=false
    private var revealAt:Long?=null
    private fun lost(code:String="scope"):Unit{
        failure=code
        finish("The player or permission changed.",MediaEvidence.INTERRUPTED)
    }
    private fun retry(code:String){
        if(!valid()||retried||code !in setOf("root","child","empty","settling","animation","owner")){
            lost(code)
            return
        }
        retried=true
        retryReason=code
        ui.postDelayed(tick,220L)
    }
    private fun step(){
        if(!active)return
        try{
            if(!valid())return lost()
            val now=SystemClock.elapsedRealtime()
            if(now>=deadline){
                failure="deadline"
                return finish("Stremio didn't confirm "+request.op.name.lowercase()+".",MediaEvidence.UNVERIFIED)
            }
            val s=snapshot()?:return retry(failure)
            val first=s.view
            val expected=plan.expectedSheet
            if(settlingChild!=null&&s.id!=settlingChild)return lost("window")
            if(s.id!=window){
                if(expected!=null&&parent==null&&first.sheet==null&&!first.overlay){
                    // Compose can publish the child heading before its rows.
                    // Waiting is read-only and cannot establish ownership.
                    val heading=MediaRules.normalized(expected.title)
                    if(first.labels.isNotEmpty()&&first.labels.none{MediaRules.normalized(it)==heading})
                        return lost("window")
                    if(settlingChild==null){settlingChild=s.id;settleUntil=now+1200L}
                    if(now>=settleUntil)return lost("window")
                    retryReason="settling";ui.postDelayed(tick,160L);return
                }
                val entering=expected!=null&&expected==first.sheet&&parent==null
                val leaving=plan.expectsParent&&parent==s.id&&(first.overlay||first.hidden)
                if(!entering&&!leaving&&!(plan.readingDestination&&effects>0))return lost("window")
            }
            if(!plan.readingDestination&&identity!=null&&first.overlay&&!first.matches(identity))
                return lost("identity")
            // Consume the reducer only after the action owners have settled. A retry
            // here has no pending effect to replay. Never compare an advancing timestamp.
            val fresh=if(plan.readingDestination)s else snapshot()?:return retry(failure)
            val v=fresh.view
            if(fresh.id!=s.id)return lost("window")
            if(!valid()||SystemClock.elapsedRealtime()>=deadline)return lost("expired")
            if(!plan.readingDestination&&identity!=null&&v.overlay&&!v.matches(identity))return lost("identity")
            if(first.title!=v.title&&first.overlay&&v.overlay)return lost("title")
            if(first.sheet!=v.sheet||first.languages!=v.languages||first.sources!=v.sources||
                first.viewport!=v.viewport||first.disabled!=v.disabled)return lost("menu_changed")
            if(first.overlay&&v.overlay&&first.clock?.duration!=v.clock?.duration)return lost("duration")
            if(!first.compatible(v)||plan.transportOwner(first)!=plan.transportOwner(v))
                return retry("animation")
            if(v.nodes.indices.any{i->
                val n=v.nodes[i]
                (n.click||n.down||n.up||n.focusable)&&
                    (s.refs[i]!=fresh.refs[i]||first.nodes[i].click!=n.click||first.nodes[i].parent!=n.parent)
            })return retry("owner")
            // Bind only once the same focused child and its actionable rows
            // survive both reads. A disappearing dialog never becomes a parent.
            if(s.id!=window){
                if(!valid()||service.activePlaybackTarget()!=target.copy(windowId=s.id))return lost("focus")
                if(!plan.readingDestination&&v.sheet!=null){
                    parent=window;binding(s.id to window)
                }else{
                    parent=null;binding(null)
                }
                window=s.id
                settlingChild=null
            }
            if(!plan.readingDestination&&v.overlay&&plan.transportOwner(v)==null&&
                request.op in setOf(PlayerOp.PAUSE,PlayerOp.RESUME)&&!settled){
                settled=true;ui.postDelayed(tick,180L);return
            }
            val summary="player_ui="+request.op+" sheet="+(v.sheet?.name?:"none")+" overlay="+v.overlay+
                " hidden="+v.hidden+" transport="+(plan.transportOwner(v)!=null)+" rows="+v.languages.size+" sources="+v.sources.size+
                " selection="+(v.languages+v.sources).count{it.selected}+" scroll="+(v.scroll!=null)
            if(summary!=surface){surface=summary;android.util.Log.i("QuestContinuous",summary)}
            val counts=v.layoutCounts.takeUnless{v.overlay}.orEmpty()
            if(layout!=counts){
                layout=counts
                if(layout.isNotEmpty())android.util.Log.i("QuestContinuous","player_layout "+layout)
            }
            val audio=ContinuousVoice.playing(service)
            if(enteredWithAudio&&v.sheet!=null&&!audio)observedMenuPause=true
            // A still-hidden first poll may be an in-flight Compose animation.
            // Sample again before spending the single alternate reveal.
            if(v.hidden&&revealAt?.let{now-it<950L}==true){
                ui.postDelayed(tick,160L)
                return
            }
            if(v.overlay)sawPlayer=true
            val action=plan.advance(v,now,audio)
            if(v.overlay&&plan.expectedSheet!=null&&action is PlayerEffect.Click){
                enteredWithAudio=audio
                if(audio&&!observedMenuPause)entryClock=v.clock
            }
            if(s.refs.isEmpty()&&action !is PlayerEffect.End&&action!=PlayerEffect.Wait)return lost("receipt_only")
            if(action==PlayerEffect.Wait){ui.postDelayed(tick,200L);return}
            if(!valid()||SystemClock.elapsedRealtime()>=deadline)return lost("expired")
            if(service.activePlaybackTarget()!=target.copy(windowId=window))return lost("focus")
            if(action is PlayerEffect.End){
                if(request.op !in setOf(PlayerOp.BACK,PlayerOp.RETURN)&&v.sheet!=null&&action.evidence in setOf(MediaEvidence.OPTIONS,MediaEvidence.MENU,MediaEvidence.MOVED))
                    choices=v.options
                return finish(action.detail,action.evidence)
            }
            if(effects>=if(request.other!=null)24 else 14)return finish("Menu action limit reached.",MediaEvidence.UNVERIFIED)
            if(action==PlayerEffect.Back&&(v.sheet==null||!sawPlayer&&parent==null&&identity==null))
                return finish("I couldn't verify the player behind this menu.",MediaEvidence.UNVERIFIED)
            fun node(i:Int):Node?=fresh.refs.getOrNull(i)?.takeIf{it==s.refs[i]&&it.isEnabled&&it.isVisibleToUser}
            val accepted=when(action){
                is PlayerEffect.Click->{
                    node(action.i)?.performAction(Node.ACTION_CLICK)==true
                }
                is PlayerEffect.Focus->node(action.i)?.performAction(Node.ACTION_FOCUS)==true
                is PlayerEffect.Scroll->{
                    val n=node(action.i)?:return lost()
                    val directional=if(action.down)Node.AccessibilityAction.ACTION_SCROLL_DOWN.id else Node.AccessibilityAction.ACTION_SCROLL_UP.id
                    val id=if(n.actionList.any{it.id==directional})directional else if(action.down)Node.ACTION_SCROLL_FORWARD else Node.ACTION_SCROLL_BACKWARD
                    n.actionList.any{it.id==id}&&n.performAction(id)
                }
                is PlayerEffect.Reveal,PlayerEffect.Back->{
                    val id=if(action is PlayerEffect.Reveal){
                        if(action.down)AccessibilityService.GLOBAL_ACTION_DPAD_DOWN else AccessibilityService.GLOBAL_ACTION_DPAD_UP
                    }else AccessibilityService.GLOBAL_ACTION_BACK
                    (service.systemActions.any{it.id==id}||action is PlayerEffect.Reveal&&version=="2.1.5")&&valid()&&service.activePlaybackTarget()==target.copy(windowId=window)&&service.performGlobalAction(id)
                }
                PlayerEffect.Destination->{
                    val app=InstalledApps(service).mediaLauncher(MediaApp.STREMIO,true).target?:return lost()
                    if(app.packageName!=pkg||!valid()||service.activePlaybackTarget()!=target.copy(windowId=window))return lost()
                    (if(request.op==PlayerOp.HOME)StremioLinks.open(service,app,StremioPage.BOARD)
                     else StremioLinks.openEpisode(service,app,identitySeries?:return lost(),null))==StremioLinks.Dispatch.DISPATCHED
                }
                else->false
            }
            if(!accepted){
                failure="rejected"
                return finish("Stremio didn't accept that control.",MediaEvidence.UNVERIFIED)
            }
            effects++
            if(action is PlayerEffect.Reveal)revealAt=SystemClock.elapsedRealtime()
            if(action is PlayerEffect.Click&&v.sheet!=null)plan.selectionAccepted(SystemClock.elapsedRealtime())
            retried=false
            ui.postDelayed(tick,if(action is PlayerEffect.Reveal)420L else 500L)
        }catch(_:Exception){failure="exception";if(active)finish("The Stremio controls couldn't be verified.",MediaEvidence.UNVERIFIED)}
    }
    private val identitySeries=identity?.series?.id
}
