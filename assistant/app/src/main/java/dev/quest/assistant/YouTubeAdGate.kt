package dev.quest.assistant

/** One Skip dispatch per ad, even if the voice request and automatic
 * observer see the same control. Only verified content clears a dispatch. */
internal class YouTubeAdGate {
    private var grant=0L
    private var stopped=false
    private var count=0
    private val attempted=mutableSetOf<Int>()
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
    fun canAttempt(window:Int,explicit:Boolean=false)=window>=0&&window !in attempted&&(explicit||monitoring)
    fun attempt(window:Int){if(attempted.add(window))count++}
    fun content(window:Int){attempted.remove(window)}
}
