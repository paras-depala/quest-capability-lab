package dev.quest.assistant

import kotlin.math.roundToInt

/** One explicit media command. Android owns the saved level behind its mute flag. */
internal object QuestVolume {
    data class State(
        val level:Int, val min:Int, val max:Int, val muted:Boolean,
        val fixed:Boolean=false, val normalMode:Boolean=true, val route:Set<Int> = emptySet()
    ) {
        fun valid()=max>0 && min in 0..max && (level in min..max || muted && level==0)
        fun describe()=if(muted) "Media muted." else
            "Media volume is "+(level*100.0/max).roundToInt()+" percent."
    }

    private const val UNVERIFIED="I couldn’t verify the media volume."
    private const val RANGE="Use a volume from zero to 100 percent."

    fun run(change:LevelChange,read:()->State?,setVolume:(Int)->Unit,mute:(Boolean)->Unit):String =
        run(change,read,setVolume,mute) {}

    fun run(change:LevelChange,read:()->State?,setVolume:(Int)->Unit,mute:(Boolean)->Unit,verified:()->Unit):String {
        fun observe()=runCatching{read()}.getOrNull()?.takeIf{it.valid()}
        val before=observe()?:return "Media volume unavailable."
        if(change==LevelChange.Read)return before.describe()
        if(before.fixed||before.min==before.max)return "Media volume is fixed."
        if(!before.normalMode)return "Volume control is unavailable during calls."
        // Positive percentages use the closest audible index. Zero explicitly requests
        // mute, preserving the pre-mute level for Android to restore on Unmute.
        val target=when(change){
            LevelChange.Read->return before.describe()
            is LevelChange.Mute->null
            is LevelChange.Set->{
                if(change.percent !in 0..100)return RANGE
                if(change.percent==0) 0 else (before.max*change.percent.toDouble()/100)
                    .roundToInt().coerceIn(maxOf(1,before.min),before.max)
            }
            is LevelChange.Adjust->{
                val points=change.percent
                if(points!=null&&points !in 1..100)return RANGE
                if(before.muted)return "Media muted. Say unmute first."
                val steps=if(points==null)1 else (before.max*points.toDouble()/100).roundToInt()
                if(steps==0)return before.describe()
                val delta=if(change.up)steps else -steps
                (before.level.toLong()+delta).coerceIn(0L,before.max.toLong()).toInt()
            }
        }
        val targetMute=(change as? LevelChange.Mute)?.muted ?: (target==0)
        val level=target?.takeIf{it>0}?.coerceAtLeast(before.min)
        if(level!=null && before.muted)return "Media muted. Say unmute first."
        // "Turn it down to 80%" must never raise an already quieter stream.
        if(change is LevelChange.Set){
            val desired=level?:0
            if(change.up==true && desired<=before.level || change.up==false && desired>before.level)
                return before.describe()
        }
        if(targetMute==before.muted && (level==null || level==before.level))return before.describe()

        // Do not fight a hardware button, a route switch or the start of a call.
        if(observe()!=before)return "Audio changed. I left the controls alone."
        try {
            if(level!=null)setVolume(level) else mute(targetMute)
        } catch(_:Exception) {
            return UNVERIFIED
        }
        val after=observe()?:return UNVERIFIED
        if(after.route!=before.route||after.min!=before.min||after.max!=before.max||
            after.fixed||!after.normalMode)return UNVERIFIED
        if(after.muted!=targetMute || level!=null && after.level!=level)
            return "Change unconfirmed. "+after.describe()
        verified()
        return after.describe()
    }
}
