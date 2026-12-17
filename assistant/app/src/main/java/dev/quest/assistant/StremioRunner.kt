package dev.quest.assistant

import android.accessibilityservice.AccessibilityService
import android.graphics.Rect
import android.os.Handler
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo as Node

/** One active-window reader and one effect at a time, owned by MediaNavigationService. */
internal class StremioRunner(private val service:MediaNavigationService,private val ui:Handler,
    private val target:PlaybackTarget,private val request:PlayerCommand,private val allowed:()->Boolean,
    identity:PlayerIdentity?,paused:Boolean,prior:TrackSpec?,original:Int?,private val binding:(Pair<Int,Int>?)->Unit,private val complete:(MediaOutcome)->Unit){
    private val pkg=target.packageName
    private val version=runCatching{service.packageManager.getPackageInfo(pkg,0).versionName}.getOrNull()
    private val plan=PlayerPlan(request,identity!=null,version=="2.1.5",identity?.series,paused,prior)
    private var active=true
    private var effects=0
    private var window=target.windowId
    private var parent:Int?=original
    private var retried=false
    private var choices=emptyList<TrackSpec>()
    private var surface=""
    private var enteredWithAudio=false
    private var observedMenuPause=false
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
        service.clearCache()
        val root=service.getRootInActiveWindow(0)?:return null
        if(root.packageName?.toString()!=pkg)return null
        val refs=mutableListOf<Node>()
        val tree=mutableListOf<PlayerNode>()
        fun visit(n:Node,p:Int,depth:Int):Boolean{
            if(depth>22||tree.size>=350||n.childCount>80||n.packageName?.toString()!=pkg||n.isPassword||n.isEditable)return false
            if(!n.isVisibleToUser)return true
            val labels=listOfNotNull(n.text,n.contentDescription).map{it.toString().take(200)}
            val text=labels.firstOrNull{it.isNotBlank()}.orEmpty()
            if(MediaRules.unsafe(labels.joinToString(" "),n.viewIdResourceName.orEmpty()))return false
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
            for(i in 0 until n.childCount)if(!visit(n.getChild(i,0)?:return false,index,depth+1))return false
            return true
        }
        if(!visit(root,-1,0)||tree.isEmpty())return null
        return Snapshot(root.windowId,PlayerView(tree),refs)
    }
    fun start(){ui.post(tick)}
    fun cancel(reason:String,e:MediaEvidence){
        if(!active)return
        finish(reason,e)
    }
    private fun finish(reason:String,e:MediaEvidence){
        if(!active)return
        active=false;ui.removeCallbacks(tick)
        val note=if(plan.changed&&e in setOf(MediaEvidence.UNVERIFIED,MediaEvidence.INTERRUPTED,MediaEvidence.STOPPED))
            " A change may already have been requested." else ""
        android.util.Log.i("QuestContinuous","player_end="+e.name+" effects="+effects+" ms="+(SystemClock.elapsedRealtime()-started))
        val paused=observedMenuPause&&e in setOf(MediaEvidence.TRACK,MediaEvidence.MENU,MediaEvidence.OPTIONS)
        val hint=if(paused)" Playback audio stopped when the menu opened. I left it alone." else ""
        complete(MediaOutcome(reason+note+hint,e,target,subtitle=plan.applied,menuPaused=paused,choices=choices))
    }
    private fun valid()=active&&allowed()&&service.getSystemService(android.os.PowerManager::class.java).isInteractive
    private fun lost()=finish("The player or permission changed.",MediaEvidence.INTERRUPTED)
    private fun step(){
        if(!active)return
        try{
            if(!valid())return lost()
            val now=SystemClock.elapsedRealtime()
            if(now>=deadline)return finish("Stremio didn't confirm "+request.op.name.lowercase()+".",MediaEvidence.UNVERIFIED)
            val s=snapshot()
            if(s==null){
                if(retried)return lost()
                retried=true
                ui.postDelayed(tick,220L);return
            }
            val v=s.view
            if(s.id!=window){
                if(plan.expectedSheet!=null&&parent==null&&v.sheet==null&&!retried){
                    retried=true;ui.postDelayed(tick,230L);return
                }
                if(plan.expectedSheet!=null&&plan.expectedSheet==v.sheet&&parent==null){
                    binding(s.id to window);parent=window;window=s.id
                }else if(plan.expectsParent&&parent==s.id&&(v.overlay||v.hidden)){
                    binding(null);window=s.id;parent=null
                }else if(effects>0&&request.op in setOf(PlayerOp.HOME,PlayerOp.EPISODES))window=s.id
                else return lost()
            }
            val summary="player_ui="+request.op+" sheet="+(v.sheet?.name?:"none")+" overlay="+v.overlay+
                " hidden="+v.hidden+" transport="+(v.transport()!=null)+" rows="+v.languages.size+" sources="+v.sources.size+
                " selection="+(v.languages+v.sources).count{it.selected}+" scroll="+(v.scroll!=null)
            if(summary!=surface){surface=summary;android.util.Log.i("QuestContinuous",summary)}
            val audio=ContinuousVoice.playing(service)
            if(enteredWithAudio&&v.sheet!=null&&!audio)observedMenuPause=true
            val action=plan.advance(v,now,audio)
            if(v.overlay&&plan.expectedSheet!=null&&action is PlayerEffect.Click)enteredWithAudio=audio
            if(action is PlayerEffect.End){
                if(!valid()||service.activePlaybackTarget()!=target.copy(windowId=window))return lost()
                if(v.sheet!=null&&action.evidence in setOf(MediaEvidence.OPTIONS,MediaEvidence.MENU,MediaEvidence.MOVED))
                    choices=v.options
                return finish(action.detail,action.evidence)
            }
            if(action==PlayerEffect.Wait){ui.postDelayed(tick,210L);return}
            if(effects>=if(request.other!=null)24 else 14)return finish("Menu action limit reached.",MediaEvidence.UNVERIFIED)
            val fresh=snapshot()?:return lost()
            if(!valid()||SystemClock.elapsedRealtime()>=deadline||s.id!=fresh.id||
                service.activePlaybackTarget()!=target.copy(windowId=window))return lost()
            val f=fresh.view
            if(f.sheet!=v.sheet||v.overlay!=f.overlay||v.hidden!=f.hidden||v.title!=f.title||
                f.clock?.duration!=v.clock?.duration||v.viewport!=f.viewport||v.languages!=f.languages||
                v.sources!=f.sources||v.delay!=f.delay||v.disabled!=f.disabled||v.loading!=f.loading||v.nodes.size!=f.nodes.size)return lost()
            fun node(i:Int):Node?=fresh.refs.getOrNull(i)?.takeIf{it==s.refs[i]&&v.nodes[i]==f.nodes[i]&&it.isEnabled}
            val accepted=when(action){
                is PlayerEffect.Click->{
                    if(request.op in setOf(PlayerOp.PAUSE,PlayerOp.RESUME)&&v.transport()!=f.transport())return lost()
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
            if(!accepted)return finish("Stremio didn't accept that control.",MediaEvidence.UNVERIFIED)
            effects++
            ui.postDelayed(tick,if(action is PlayerEffect.Reveal)420L else 500L)
        }catch(_:Exception){if(active)finish("The Stremio controls couldn't be verified.",MediaEvidence.UNVERIFIED)}
    }
    private val identitySeries=identity?.series?.id
}
