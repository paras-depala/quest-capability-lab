package dev.quest.assistant

import android.os.Handler
import android.os.Looper
import android.os.SystemClock

/** User-started, fixed local media actions. Never synthesize a microphone or a voice score. */
internal object ContinuousChecks {
    private val ui=Handler(Looper.getMainLooper())
    private val session get()=AssistantSession
    private class Job(val app:MediaApp,val epoch:Long,val thread:String,val started:Long,
        val flow:Boolean=false,val context:Boolean=false,val player:Boolean=false,var index:Int=0,var serial:Long=0,val alternate:Boolean=false,val movie:Boolean=false,val restore:Boolean=false,val replacement:Boolean=false){
        var limited=false
    }
    private val Job.restoreIndex get()=index - (if(replacement)1 else 0)
    private val Job.label get()=if(replacement)"ALTERNATE" else if(restore)"RESTORE" else if(movie)"FILM" else if(alternate)"TRACKS" else if(player)"PLAYER" else if(context)"CONTEXT" else app.name
    private val playerSequence=listOf(
        "Play Wistoria Wand and Sword season one episode one on Stremio 2D" to MediaEvidence.PLAYER_CONTROL,
        "Pause" to MediaEvidence.PAUSED,
        "Play" to MediaEvidence.RESUMED,
        "Show the controls" to MediaEvidence.MENU,
        "Audio tracks" to MediaEvidence.MENU,
        "What audio tracks are available?" to MediaEvidence.OPTIONS,
        "Close this menu" to MediaEvidence.MENU,
        "Subtitles" to MediaEvidence.MENU,
        "What subtitle languages are available?" to MediaEvidence.OPTIONS,
        "Scroll down" to MediaEvidence.MOVED,
        "Scroll up" to MediaEvidence.MOVED,
        "Back to the video" to MediaEvidence.MENU,
        "Show the controls" to MediaEvidence.MENU,
        "Main menu" to MediaEvidence.MENU)
    private val episodeSequence=playerSequence.dropLast(1)+listOf(
        "Back to the episode list" to MediaEvidence.MENU,
        "Scroll down" to MediaEvidence.MOVED,
        "Scroll up" to MediaEvidence.MOVED)
    private val restoreSequence=listOf(
        "Play Breaking Bad season one episode one on Stremio 2D" to MediaEvidence.PLAYER_CONTROL,
        "Subtitles" to MediaEvidence.MENU,
        "What subtitle languages are available?" to MediaEvidence.OPTIONS,
        "Scroll down" to MediaEvidence.MOVED,
        "Scroll up" to MediaEvidence.MOVED,
        "Current subtitles" to MediaEvidence.OPTIONS,
        "French subtitles" to MediaEvidence.TRACK,
        "Turn subtitles off" to MediaEvidence.TRACK,
        "English subtitles" to MediaEvidence.TRACK,
        "Back to the video" to MediaEvidence.MENU,
        "Show the controls" to MediaEvidence.MENU)
    private val replacementSequence=listOf(playerSequence.first(),
        "It's buffering" to MediaEvidence.PLAYER_CONTROL)+restoreSequence.drop(1)
    private val Job.steps get()=if(alternate)episodeSequence else if(replacement)replacementSequence else if(restore)restoreSequence else playerSequence
    private val contextSequence=listOf(
        "Search YouTube for Chinese dragons" to MediaEvidence.MATCHING_RESULTS,
        "Play the first video" to MediaEvidence.PLAYER_CONTROL,
        "Select by verified title" to MediaEvidence.PLAYER_CONTROL,
        "Freeze the video" to MediaEvidence.PAUSED,
        "Carry on" to MediaEvidence.RESUMED,
        "Pause" to MediaEvidence.PAUSED,
        "Go back" to MediaEvidence.MATCHING_RESULTS)
    private var job:Job?=null
    var report=""
        private set
    private fun note(value:String){
        report=value
        android.util.Log.i("QuestContinuous","check "+value)
    }
    private fun record(j:Job,state:String){
        val audit=if(j.player)" attempt="+j.started+" evidence="+session.checkEvidence.name else ""
        note(j.label+" step="+(j.index+1)+" "+state+audit)
    }
    private fun end(j:Job,why:String){
        if(job!==j)return
        job=null
        record(j,if(j.limited&&why=="observed")"partial" else why)
        val warning=if(j.restore&&j.restoreIndex in 6..8)" English may need restoring. Check Subtitles." else ""
        session.report("Media check "+report+warning)
    }
    fun active()=job!=null
    fun stop(){job?.let{end(it,"stopped")}}
    private val sequence=listOf(
        "Search YouTube for Markiplier" to MediaEvidence.MATCHING_RESULTS,
        "Select the first video" to MediaEvidence.PLAYER_CONTROL,
        "Could you pause the video?" to MediaEvidence.PAUSED,
        "Carry on" to MediaEvidence.RESUMED,
        "Go back and search for Chinese dragons" to MediaEvidence.MATCHING_RESULTS,
        "Play the second one" to MediaEvidence.PLAYER_CONTROL,
        "Play the first one instead" to MediaEvidence.PLAYER_CONTROL,
        "Rosie, pause" to MediaEvidence.PAUSED,
        "Go back" to MediaEvidence.MATCHING_RESULTS)
    fun start(app:MediaApp,flow:Boolean=false){
        if(flow&&app!=MediaApp.YOUTUBE)return
        if(job!=null||session.busy||!session.mediaPreauthorized||!BackgroundVoiceService.enabled()||
            !MediaNavigation.available()||app==MediaApp.NETFLIX)return
        val j=Job(app,session.nativePermissionEpoch,session.activeThreadId(),SystemClock.elapsedRealtime(),flow)
        job=j
        val text=if(flow)sequence.first().first else if(app==MediaApp.YOUTUBE)"Search YouTube for Chinese dragons"
            else "Play Overlord season one episode one on Stremio 2D"
        dispatch(j,text)
    }
    fun startPlayer(alternate:Boolean=false,movie:Boolean=false,restore:Boolean=false,replacement:Boolean=false){
        if(job!=null||session.busy||!session.playerCheckAvailable()||!MediaNavigation.available())return
        val j=Job(MediaApp.STREMIO,session.nativePermissionEpoch,session.activeThreadId(),
            SystemClock.elapsedRealtime(),player=true,alternate=alternate,movie=movie,restore=restore||replacement,replacement=replacement)
        job=j
        dispatch(j,if(j.restore)j.steps.first().first else if(movie)"Play the film Night of the Living Dead (1968) on Stremio 2D"
            else if(alternate)"Play Overlord season one episode one on Stremio 2D" else playerSequence.first().first)
    }
    fun startContext(){
        if(job!=null||session.busy||!session.checkContextAvailable()||!MediaNavigation.available())return
        val j=Job(MediaApp.YOUTUBE,session.nativePermissionEpoch,session.activeThreadId(),
            SystemClock.elapsedRealtime(),context=true)
        job=j
        dispatch(j,contextSequence.first().first)
    }
    private fun valid(j:Job)=job===j&&session.nativePermissionEpoch==j.epoch&&session.activeThreadId()==j.thread&&
        session.mediaPreauthorized&&(if(j.player)session.playerCheckAvailable() else if(j.context)session.checkContextAvailable() else BackgroundVoiceService.enabled())&&
        SystemClock.elapsedRealtime()-j.started<480_000L
    private fun dispatch(j:Job,text:String){
        if(!valid(j)||session.busy){end(j,"unavailable");return}
        j.serial=session.replySerial
        session.resetCheckEvidence()
        record(j,"running")
        if(j.player&&j.index>0){
            val current=MediaNavigation.playbackTarget()?:return end(j,"lost_focus")
            if(!session.checkPlayerBound(current,j.alternate&&j.index>=14))return end(j,"changed")
            val step=MediaConversation.parse(text)?:return end(j,"unrecognized")
            val prior=if(j.restore)when(j.restoreIndex){5,6->"en";7->"fr";8->"off";else->null} else null
            val bound=if(prior!=null)(step as? PlayerCommand)?.copy(testPrior=prior)
                ?:return end(j,"unrecognized") else step
            session.followMedia(text,bound,false){valid(j)}
        }else if(j.context){
            when(j.index){
                3->if(!session.checkModelPause{valid(j)})return end(j,"unavailable")
                else->{
                    val step=if(j.index==2)MediaNavigation.checkedTitlePick() else MediaConversation.parse(text)
                    if(step==null)return end(j,"unrecognized")
                    session.followMedia(text,step,false){valid(j)}
                }
            }
        }else if(j.index==0&&!j.flow){
            val request=MediaRules.parse(text)?:return end(j,"unrecognized")
            session.backgroundMedia(text,request,{valid(j)},false)
        }else if(!BackgroundVoiceService.runCheckTurn(text))return end(j,"no_background")
        ui.postDelayed({observe(j)},500L)
    }
    private fun observe(j:Job){
        if(job!==j)return
        if(!valid(j)){end(j,"expired");return}
        if(session.busy){ui.postDelayed({observe(j)},500L);return}
        val expected=when{
            j.player->j.steps[j.index].second
            j.context->contextSequence[j.index].second
            j.flow->sequence[j.index].second
            j.app==MediaApp.YOUTUBE&&j.index<2->MediaEvidence.MATCHING_RESULTS
            j.app==MediaApp.YOUTUBE&&j.index==4->MediaEvidence.RESUMED
            j.app==MediaApp.YOUTUBE&&j.index>=3->MediaEvidence.PAUSED
            else->MediaEvidence.PLAYER_CONTROL
        }
        val current=MediaNavigation.playbackTarget()
        // Only a scoped unavailable result may skip to a new phase. An interrupted
        // operation, lost identity, cancellation or ambiguous mutation ends the job.
        val optional=j.player&&current!=null&&session.checkPlayerBound(current)&&
            (if(j.restore)j.restoreIndex in setOf(3,4,5) else j.index in setOf(1,2,4,5,7,8,9,10))&&
            session.checkEvidence in setOf(MediaEvidence.UNVERIFIED,MediaEvidence.BOUNDARY)
        val next=if(!optional)j.index+1 else if(j.restore){
            if(j.restoreIndex==5)j.index+4 else j.index+1
        }else when(j.index){1->3;4->7;7->12;else->j.index+1}
        if(session.replySerial!=j.serial+1||!optional&&session.checkEvidence!=expected||
            current?.app!=j.app||j.player&&current.packageName!="com.stremio.twod"){end(j,"unverified");return}
        if(optional)j.limited=true
        if(j.index==(if(j.player)j.steps.lastIndex else if(j.context)contextSequence.lastIndex else if(j.flow)sequence.lastIndex else if(j.app==MediaApp.YOUTUBE)5 else 2)){end(j,"observed");return}
        val target=MediaNavigation.playbackTarget()?:return end(j,"lost_focus")
        val token=session.operationToken()
        record(j,if(optional)"limited" else "observed")
        ui.postDelayed({
            if(!valid(j)||session.busy||session.operationToken()!=token||session.replySerial!=j.serial+1||
                MediaNavigation.playbackTarget()!=target){end(j,"changed");return@postDelayed}
            while(++j.index<next)record(j,"skipped")
            val text=if(j.player)j.steps[j.index].first else if(j.context)contextSequence[j.index].first else if(j.flow)sequence[j.index].first else if(j.app==MediaApp.YOUTUBE) {
                when(j.index){1->"Go back and search for Markiplier";2->"Select the first video";4->"Resume";else->"Pause"}
            }else if(j.index==1)"It's buffering" else "Play the next episode"
            dispatch(j,text)
        },when{j.player->if(j.index==0)6000L else 850L;j.context->1100L;j.flow->if(j.index==2)2600L else 800L;j.index==2->11000L;j.index==4->1400L;j.app==MediaApp.YOUTUBE->7500L;else->6500L})
    }
}
