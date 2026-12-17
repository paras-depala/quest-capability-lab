package dev.quest.assistant

/**
 * Main-thread ownership of the Android media mute flag. Never set a volume index and
 * never toggle. An external unmute or a changed nonzero level relinquishes ownership.
 */
internal class SpeechMediaMute(
    private val state:()->State?,
    private val adjust:(Boolean)->Unit,
    private val event:(String)->Unit
) {
    data class State(val muted:Boolean,val volume:Int,val available:Boolean)
    private var owner:PlaybackTarget?=null
    private var previous=0
    private var expires=0L
    private var unavailable=false
    private var retries=0
    private var releasing=false
    val active get()=owner!=null

    private fun read()=runCatching { state() }.getOrNull()
    private fun clear(reason:String){
        owner=null
        releasing=false
        event(reason)
    }

    fun begin(now:Long,target:PlaybackTarget?){
        if(active||unavailable||target==null||target.packageName !in target.app.packages||
            target.app!=MediaApp.YOUTUBE&&target.packageName!="com.stremio.twod")return
        val before=read()
        if(before==null||!before.available||before.muted||before.volume<=0){
            event("skipped")
            return
        }
        if(runCatching{adjust(true)}.isFailure){
            unavailable=true
            event("unavailable")
            return
        }
        val after=read()
        if(after!=null&&!after.muted){
            unavailable=true
            event("unavailable")
            return
        }
        previous=before.volume
        owner=target
        expires=now+28_000L
        retries=0
        if(after==null)release() else event("on")
    }

    private fun overridden(current:State?)=current!=null&&
        (!current.muted||current.volume>0&&current.volume!=previous)

    fun check(now:Long,current:PlaybackTarget?,permitted:Boolean){
        if(!active)return
        if(!permitted||current!=owner||now>=expires||releasing){release();return}
        val observed=read()
        if(overridden(observed))clear("override")
        else if(observed?.available!=true)release()
    }

    fun release(){
        if(!active)return
        if(overridden(read())){clear("override");return}
        releasing=true
        runCatching{adjust(false)}
        val after=read()
        if(after?.muted==false){clear("off");return}
        unavailable=true
        if(++retries>=3)clear("restore_failed")
    }
}
