package dev.quest.assistant

/** One Skip dispatch per ad, even if the voice request and automatic
 * observer see the same control. Only verified content clears a dispatch. */
internal class YouTubeAdGate {
    private var grant=0L
    private var stopped=false
    private var count=0
    data class Part(val index:Int,val total:Int)
    private val attempted=mutableMapOf<Int,Part?>()
    val monitoring get()=grant!=0L&&!stopped&&count<24

    fun session(id:Long){
        if(grant==id)return
        grant=id
        stopped=false
        count=0
        attempted.clear()
    }
    fun stop(){stopped=true}
    fun resume(){stopped=false}
    fun canAttempt(window:Int,explicit:Boolean=false,part:Part?=null,selection:Boolean=false):Boolean {
        // A currently authorized selection may skip its own pre-roll without
        // starting a passive watch or enabling the microphone.
        if(window<0||!(explicit||monitoring||selection&&!stopped&&count<24))return false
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
