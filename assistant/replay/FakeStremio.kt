package dev.quest.assistant

import android.os.Handler
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo as Node

/** Synthetic structural fixtures derived from Quest observations. Never import a device dump. */
internal class FakeStremio(val film:Boolean=false) {
    enum class Screen { HIDDEN, PLAYER, AUDIO, SUBS, HOME, EPISODES, DIALOG }
    val ui=Handler()
    val voice=BackgroundVoiceWindow(0,true)
    val service=MediaNavigationService()
    val identity=PlayerIdentity(StremioSeries("tt0000001","Fixture",emptyList(),if(film)1968 else null),
        if(film)null else StremioEpisode(EpisodeNumber(1,1),"Pilot"))
    var screen=Screen.HIDDEN
    var granted=true
    var audioFormat=film
    var track="English"
    var subtitle="English"
    var languages=listOf("English","Japanese")
    // Source names describe files. The selected language can differ.
    var subtitleSources=emptyMap<String,String>()
    var marked=false
    var showDelay=false
    var pgs=false
    var showAdjustments=false
    var disabledAdjustment=false
    var extraLabel=false
    var autoDismissAudio=false
    var ignoreAudio=false
    var longList=false
    var compact=true
    var duplicate=false
    var stale=false
    var wrongOwner=false
    var delay=0L
    var lostChild=0
    var loading=false
    var reject=false
    var swallow=false
    var sameWindow=false
    var page=0
    var focus=0
    var allowedWindow=10
    var parent:Pair<Int,Int>?=null
    var runner:StremioRunner?=null
    var starts=SystemClock.now
    var position=15L
    var playing=true
        set(on){
            if(field)position+=SystemClock.now-starts
            field=on
            starts=SystemClock.now
            service.audio.isMusicActive=on
        }
    private var tick=0
    val effects=mutableListOf<String>()
    var knownPause=false
    var pauseClock:StremioPlayer.Clock?=null
    var prior:TrackSpec?=null
    init {
        SystemClock.now=0
        starts=0
        position=15_000
        service.audio.isMusicActive=true
        service.perform=::dispatch
        service.read=::snapshot
    }
    fun later(ms:Long,f:()->Unit){ui.postDelayed(Runnable{f()},ms)}
    private fun dispatch(key:String):Boolean{
        effects+=key
        if(reject)return false
        if(swallow)return true
        later(delay){
            when(key){
                "reveal"->screen=Screen.PLAYER
                "toggle"->playing=!playing
                "audio","subs"->{
                    playing=false
                    screen=if(key=="audio")Screen.AUDIO else Screen.SUBS
                    if(!sameWindow)service.window=++allowedWindow
                    page=0
                }
                "back"->{screen=Screen.PLAYER;service.window=10}
                "home"->{screen=Screen.HOME;service.window=30;playing=false}
                "episodes"->{screen=Screen.EPISODES;service.window=40;playing=false;page=0}
                "source"->subtitle=""
                "down"->page++
                "up"->page--
                else->when{
                    key.startsWith("subtitle-")->subtitle=key.removePrefix("subtitle-")
                    key.startsWith("audio-")->{
                        if(!ignoreAudio)track=key.removePrefix("audio-")
                        if(autoDismissAudio){screen=Screen.PLAYER;service.window=10}
                    }
                    key.startsWith("focus-")->focus=key.removePrefix("focus-").toInt()
                    else->error("Unexpected simulated action: "+key)
                }
            }
        }
        return true
    }
    private fun node(id:String,label:String?=null,children:List<Node> = emptyList(),click:Boolean=false,
        w:Int=500,h:Int=60,scroll:Boolean=false,focusIndex:Int?=null):Node{
        val actions=buildList{
            if(click)add(Node.ACTION_CLICK)
            if(scroll&&page<1)add(Node.AccessibilityAction.ACTION_SCROLL_DOWN.id)
            if(scroll&&page>0)add(Node.AccessibilityAction.ACTION_SCROLL_UP.id)
            if(focusIndex!=null)add(Node.ACTION_FOCUS)
        }
        return Node(id,service.window,label,children,actions,w,h){a->
            dispatch(when(a){
                Node.AccessibilityAction.ACTION_SCROLL_DOWN.id->"down"
                Node.AccessibilityAction.ACTION_SCROLL_UP.id->"up"
                Node.ACTION_FOCUS->"focus-"+focusIndex
                else->id
            })
        }.also{it.isFocused=focusIndex==focus}
    }
    private fun button(id:String,label:String)=node(id,children=listOf(node(id+"-label",label)),click=true)
    private fun player():List<Node>{
        val secs=(position+if(playing)SystemClock.now-starts else 0L)/1000
        val time=(secs/60).toString()+":"+(secs%60).toString().padStart(2,'0')
        val keys=buildList{
            add(node("toggle",click=true,w=163,h=163))
            if(!film)add(node("next",click=true,w=81,h=81))
        }
        return buildList{
            add(node("title",if(stale)"Other S1E2" else if(film)"Fixture (1968)" else "Fixture S1E1 Pilot"))
            add(node("group",children=keys))
            if(duplicate)add(node("ambiguous",children=keys))
            add(node("time",time));add(node("duration","22:00"))
            add(button("subs","Subtitles"));add(button("audio","Audio Tracks"));add(button("speed","Playback Speed"))
            if(loading)add(node("buffering","Buffering"))
        }
    }
    private fun picker(audio:Boolean):List<Node>{
        val list=when{
            audio&&audioFormat->listOf("5.1 Surround Sound (AAC)")
            audio->listOf("English (Stereo)","Japanese (Stereo)")
            longList->if(page==0)listOf("English","French","Spanish") else listOf("Spanish","German","Japanese")
            else->languages
        }
        val rows=list.mapIndexed{i,text->
            val name=text.substringBefore(" (")
            val id=(if(audio)"audio-" else "subtitle-")+name
            node(id,children=listOf(node("label-"+i,text)),click=true,focusIndex=i).also{
                it.isSelected=marked&&name==if(audio)track else subtitle
            }
        }
        return buildList{
            if(!compact)add(node("handle","Drag handle"))
            add(node("heading",if(audio)"Audio Tracks" else "Subtitles"))
            add(node("languages",children=rows,scroll=longList&&!audio))
            if(!audio){
                if(subtitle.isEmpty()){
                    add(node("disabled","Subtitles disabled"));add(node("empty","No track selected"))
                }else{
                    add(node("sources",children=listOf(node("source",children=listOf(
                        node("source-label",subtitleSources[subtitle]?:if(pgs)"$subtitle (Full)" else subtitle),
                        if(pgs)node("wrapper",children=listOf(node("format","PGS"))) else node("format","SSA")
                    ),click=true))))
                    if(showAdjustments){
                        // Separate nodes on the 2.1.5 menu. These numbers are synthetic.
                        for((i,name) in listOf("Delay","Size","Vertical offset").withIndex()){
                            add(node("minus-$i",click=true))
                            add(node("field-$i",name))
                            add(node("value-$i",if(i==1)"100%" else "0"))
                            add(node("plus-$i",click=true))
                        }
                    }else repeat(6){i->add(node("adjust-"+i,click=true).also{it.isEnabled=!disabledAdjustment||i!=0})}
                    if(extraLabel)add(node("unrelated","Other options"))
                    if(showDelay)add(node("delay","Delay"))
                }
            }
        }
    }
    private fun snapshot():Node{
        tick++
        val content=when(screen){
            Screen.HIDDEN->List(5){node("blank-"+it)}
            Screen.PLAYER->player()
            Screen.AUDIO->picker(true)
            Screen.SUBS->picker(false)
            Screen.DIALOG->listOf(button("danger","Register"))
            Screen.HOME->listOf(node("home","Home"),node("library","Library"),node("discover","Discover"),
                node("settings","Settings"),node("input",children=listOf(button("unrelated","Account settings"))).also{
                    it.isEditable=true;it.isFocused=true;it.className="android.widget.EditText"
                })
            Screen.EPISODES->listOf(node("show","Fixture"),node("vertical",h=725,scroll=true,children=
                listOf(node("seasons",h=83,scroll=true,children=listOf(button("tab","Season 1"))))+
                List(5){i->node("episode-"+i,click=true,children=listOf(
                    node("number-"+i,(page*5+i+1).toString()+". Story"),
                    node("metadata-"+i,children=listOf(node("plot-"+i,"A character learns why a distant town asks everyone to register for a competition each year.")))
                ))}
            ))
        }
        return node("root",children=content,h=495).also{
            if(!service.front||wrongOwner)it.packageName="other.app"
            if(tick==lostChild)it.missingChild=true
        }
    }
    fun run(cmd:PlayerCommand, trusted:Boolean=true):MediaOutcome{
        effects.clear()
        val results=mutableListOf<MediaOutcome>()
        val t=requireNotNull(service.activePlaybackTarget())
        val request=if(cmd.op==PlayerOp.RESUME)cmd.copy(menuPauseClock=pauseClock) else cmd
        val r=StremioRunner(service,ui,t,request,{granted},if(trusted)identity else null,knownPause,prior,
            parent?.takeIf{it.first==t.windowId}?.second,{parent=it}){results+=it}
        runner=r
        r.start()
        ui.drain()
        val result=results.single()
        if(result.evidence==MediaEvidence.PAUSED||result.menuPaused)knownPause=true
        if(result.menuPaused)pauseClock=result.clock
        if(result.evidence in setOf(MediaEvidence.PAUSED,MediaEvidence.RESUMED))pauseClock=null
        if(result.evidence==MediaEvidence.RESUMED)knownPause=false
        result.subtitle?.let{prior=it}
        runner=null
        return result
    }
}
