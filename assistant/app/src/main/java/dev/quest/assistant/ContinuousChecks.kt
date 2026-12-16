package dev.quest.assistant

import android.os.Handler
import android.os.Looper
import android.os.SystemClock

/** User-started, fixed local media actions. Never synthesize a microphone or a voice score. */
internal object ContinuousChecks {
    private val ui=Handler(Looper.getMainLooper())
    private val session get()=AssistantSession
    private class Job(val app:MediaApp,val epoch:Long,val thread:String,val started:Long,
        val flow:Boolean=false,var index:Int=0,var serial:Long=0)
    private var job:Job?=null
    var report=""
        private set
    private fun note(value:String){
        report=value
        android.util.Log.i("QuestContinuous","check "+value)
    }
    private fun end(j:Job,why:String){
        if(job!==j)return
        job=null
        note(j.app.name+" step="+(j.index+1)+" "+why)
        session.report("Media check "+report)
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
    private fun valid(j:Job)=job===j&&session.nativePermissionEpoch==j.epoch&&session.activeThreadId()==j.thread&&
        session.mediaPreauthorized&&BackgroundVoiceService.enabled()&&SystemClock.elapsedRealtime()-j.started<480_000L
    private fun dispatch(j:Job,text:String){
        if(!valid(j)||session.busy){end(j,"unavailable");return}
        j.serial=session.replySerial
        session.resetCheckEvidence()
        note(j.app.name+" step="+(j.index+1)+" running")
        if(j.index==0&&!j.flow){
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
            j.flow->sequence[j.index].second
            j.app==MediaApp.YOUTUBE&&j.index<2->MediaEvidence.MATCHING_RESULTS
            j.app==MediaApp.YOUTUBE&&j.index==4->MediaEvidence.RESUMED
            j.app==MediaApp.YOUTUBE&&j.index>=3->MediaEvidence.PAUSED
            else->MediaEvidence.PLAYER_CONTROL
        }
        if(session.replySerial!=j.serial+1||session.checkEvidence!=expected||
            MediaNavigation.playbackTarget()?.app!=j.app){end(j,"unverified");return}
        if(j.index==(if(j.flow)sequence.lastIndex else if(j.app==MediaApp.YOUTUBE)5 else 2)){end(j,"observed");return}
        val target=MediaNavigation.playbackTarget()?:return end(j,"lost_focus")
        val token=session.operationToken()
        note(j.app.name+" step="+(j.index+1)+" observed")
        ui.postDelayed({
            if(!valid(j)||session.busy||session.operationToken()!=token||session.replySerial!=j.serial+1||
                MediaNavigation.playbackTarget()!=target){end(j,"changed");return@postDelayed}
            j.index++
            val text=if(j.flow)sequence[j.index].first else if(j.app==MediaApp.YOUTUBE) {
                when(j.index){1->"Go back and search for Markiplier";2->"Select the first video";4->"Resume";else->"Pause"}
            }else if(j.index==1)"It's buffering" else "Play the next episode"
            dispatch(j,text)
        },when{j.flow->if(j.index==2)2600L else 800L;j.index==2->11000L;j.index==4->1400L;j.app==MediaApp.YOUTUBE->7500L;else->6500L})
    }
}
