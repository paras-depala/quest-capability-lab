package android.os

import java.util.PriorityQueue

object SystemClock {
    var now=0L
    fun elapsedRealtime()=now
}

class PowerManager { var isInteractive=true }

/** Stable order and virtual time. A 15 second deadline costs no real sleep. */
class Handler {
    private data class Event(val due:Long,val order:Long,val task:Runnable)
    private val queue=PriorityQueue(compareBy(Event::due,Event::order))
    private var sequence=0L
    fun post(task:Runnable)=postDelayed(task,0L)
    fun postDelayed(task:Runnable,delay:Long)=queue.add(Event(SystemClock.now+delay,sequence++,task))
    fun removeCallbacks(task:Runnable){queue.removeIf{it.task===task}}
    fun drain(){
        var count=0
        while(queue.isNotEmpty()){
            check(++count<400){"A callback loop failed to terminate"}
            val event=queue.remove()
            SystemClock.now=event.due
            event.task.run()
        }
    }
}
