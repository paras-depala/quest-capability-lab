package dev.quest.assistant

/** One Skip dispatch per ad, even if the voice request and automatic
 * observer see the same control. Only verified content clears a dispatch. */
internal class YouTubeAdGate {
    private var grant=0L
    private var stopped=false
    private var watchStart:Long?=null
    private var count=0
    data class Part(val index:Int,val total:Int)
    private val attempted=mutableMapOf<Int,Part?>()
    val monitoring get()=grant!=0L&&!stopped&&count<24

    fun session(id:Long){
        if(grant==id)return
        grant=id
        watchStart=null
        stopped=false
        count=0
        attempted.clear()
    }
    fun stop(){stopped=true}
    fun resume(){
        stopped=false
        watchStart=null
    }
    // The passive four-hour bound belongs to the grant, not each newly
    // discovered player. A new explicit play request may resume the watch.
    fun canMonitor(now:Long,enabled:Boolean):Boolean {
        if(!enabled||!monitoring)return false
        val start=watchStart?:return true
        return now-start in 0L until 4*60*60_000L
    }
    fun watching(now:Long){
        if(watchStart==null)watchStart=now
    }
    fun canAttempt(window:Int,explicit:Boolean=false,part:Part?=null,selection:Boolean=false,
                   automatic:Boolean=true):Boolean {
        // A currently authorized selection may skip its own pre-roll without
        // starting a passive watch or enabling the microphone.
        val permitted=automatic&&(monitoring||selection&&!stopped&&count<24)
        if(window<0||!explicit&&!permitted)return false
        if(window !in attempted)return true
        val previous=attempted[window]?:return false
        return part!=null&&previous.total==part.total&&part.index==previous.index+1
    }
    fun attempt(window:Int,part:Part?=null){
        if(window !in attempted||attempted[window]!=part)count++
        attempted[window]=part
    }
    fun content(window:Int){attempted.remove(window)}
}

/** End a passive watch on sustained silence, keeping the quicker cadence
 * through a countdown or transient loss of player evidence. The cheap audio
 * probe can re-enrol the player on resume without touching any controls. */
internal class YouTubeAdCadence {
    private var unknownSince:Long?=null
    private var quietSince:Long?=null

    fun next(now:Long,recognized:Boolean,ad:Boolean,audible:()->Boolean):Long? {
        if(recognized)unknownSince=null
        else {
            val start=unknownSince?:now.also{unknownSince=it}
            if(now-start>=12_000L)return null
        }
        if(ad||audible())quietSince=null
        else {
            val start=quietSince?:now.also{quietSince=it}
            if(now-start>=3_600L)return null
        }
        return if(ad||!recognized)650L else 1_800L
    }
}
