package dev.quest.assistant

/** A pick belongs to one uninterrupted interval of XR input focus. */
internal class RoomSelection {
    @Volatile private var generation = 0L
    @Volatile private var accepting = false
    private val reactions = mutableMapOf<String, Long>()

    @Synchronized fun focus(enabled: Boolean) {
        if (accepting != enabled) {
            generation++
            accepting = enabled
        }
    }

    @Synchronized fun ticket(): Long? = generation.takeIf { accepting }

    @Synchronized fun choose(ticket: Long, name: String, now: Long, cooldown: Long): Boolean {
        if (!accepting || generation != ticket || name !in setOf("Chat", "Work")) return false
        val last = reactions[name]
        if (last == null || now - last >= cooldown) reactions[name] = now
        // A cooldown affects only the animation. Switching back is always possible.
        return true
    }

    @Synchronized fun reactionAt(name: String): Long? = reactions[name]
}

/** Preserve the original animation cadence in focus. Settle once on focus
 * loss so a raised arm is not left frozen behind the active app. */
internal class RoomAnimationClock {
    private var lastTick=0L
    private var wasFocused=false

    fun update(now:Long,focused:Boolean,place:Boolean):Boolean {
        if(!place&&focused==wasFocused&&(!focused||now-lastTick<35L))return false
        wasFocused=focused
        lastTick=now
        return true
    }
}
