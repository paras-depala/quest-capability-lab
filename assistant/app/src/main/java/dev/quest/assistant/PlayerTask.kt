package dev.quest.assistant

/**
 * A close addresses the named Android task even when the Quest room hides it.
 * Unlike a resize, it does not require a drawn panel or usable geometry.
 * No other app, system surface or second task is a substitute.
 */
internal data class PlayerTask(val target: CloseTarget, val uid: Int, val id: String, val task: Int) {
    companion object {
        private const val HEADER = "    VolumetricWindow {\n"
        private val token = Regex("""VolumetricWindowToken \{ scope = 1, token = [\w.$@]+, persistableToken = ([a-f0-9]{8}(?:-[a-f0-9]{4}){3}-[a-f0-9]{12}) \}""")
        private val record = Regex("""([1-9]\d*): ([\w.]+)/([\w.$]+) bounds=\[-?\d+,-?\d+]\[-?\d+,-?\d+] userId=0 visible=(?:true|false)""")

        private data class Owner(val pkg: String, val uid: Int, val id: String, val task: Int)
        private fun owner(text: String): Owner? {
            val lines = text.split('\n')
            fun field(prefix: String) = lines.singleOrNull { it.startsWith(prefix) }?.removePrefix(prefix)
            fun value(key: String) = field("      $key: ")
            if (value("active") != "true" || value("hosted") != "false" ||
                value("layerType") !in setOf("QUAD", "CYLINDER") ||
                value("windowContainerToken")?.contains(" type=standard}") != true) return null
            val uid = value("creatorUid")?.toIntOrNull()?.takeIf { it in 10000..99999 } ?: return null
            val id = token.matchEntire(value("volumetricWindowToken") ?: return null)?.groupValues?.get(1) ?: return null
            val row = record.matchEntire(field("         taskId=") ?: return null)?.groupValues ?: return null
            if (field("         topActivity=") != "ComponentInfo{" + row[2] + "/" + row[3] + "}") return null
            return Owner(row[2], uid, id, row[1].toIntOrNull() ?: return null)
        }

        private fun records(snapshot: String): List<String> {
            if (!snapshot.startsWith(HEADER) || !snapshot.endsWith("    }\n") ||
                snapshot.length > WindowTransport.MAX_SNAPSHOT_BYTES) return emptyList()
            return snapshot.split(HEADER).drop(1).takeIf { rows ->
                rows.all { it.endsWith("    }\n") && it.indexOf("    }\n") == it.length - 6 }
            }.orEmpty()
        }

        fun find(snapshot: String?, target: CloseTarget, uid: Int): PlayerTask? {
            if (snapshot == null || uid !in 10000..99999) return null
            val rows = records(snapshot)
            // Count even unparseable and hidden activities. App-wide stop is unsafe
            // if another task is present. A passive, taskless decoration is harmless.
            val entry = rows.singleOrNull { row ->
                row.lineSequence().any { (it.startsWith("         taskId=") || it.startsWith("         topActivity=")) &&
                    it.contains(target.pkg + "/") }
            } ?: return null
            val current = owner(entry) ?: return null
            if (current.pkg != target.pkg || current.uid != uid) return null
            if (snapshot.lineSequence().count { it.contains("persistableToken = " + current.id + " ") } != 1 ||
                snapshot.lineSequence().count { it.startsWith("         taskId=" + current.task + ":") } != 1 ||
                rows.any { it !== entry && it.contains("      creatorUid: $uid\n") && it.contains("         taskId=") })
                return null
            return PlayerTask(target, uid, current.id, current.task)
        }
    }

    /** A missing or truncated dump, retained hidden task or reopened player isn't a close receipt. */
    fun gone(snapshot: String?): Boolean {
        if (snapshot == null || records(snapshot).none { owner(it) != null }) return false
        return snapshot.lineSequence().none {
            it.contains(id) || it.contains(target.pkg + "/") || it == "      creatorUid: $uid" ||
                it.startsWith("         taskId=$task:")
        }
    }
}

/** Fixed Wireless ADB player stop, bound to the task from the latest snapshot. */
internal object PlayerStopTransport {
    fun matches(task: PlayerTask, snapshot: String?) =
        task.uid in 10000..99999 && task.task > 0 && WindowTransport.validWindowId(task.id) &&
            PlayerTask.find(snapshot, task.target, task.uid) == task

    fun arguments(target: CloseTarget): List<String> = when (target) {
        CloseTarget.YOUTUBE, CloseTarget.STREMIO -> listOf("stop-app", "--user", "0", target.pkg)
    }
}

/** One close attempt per request. Even a lost acknowledgement leads only to observations. */
internal object PlayerClose {
    enum class Result { CHANGED, CLOSED, UNCONFIRMED, INTERRUPTED }

    fun stop(before: PlayerTask, allowed: () -> Boolean, read: () -> String?,
             dispatch: (PlayerTask) -> Boolean, delay: () -> Unit): Result {
        if (!allowed()) return Result.INTERRUPTED
        if (PlayerTask.find(read(), before.target, before.uid) != before) return Result.CHANGED
        if (!allowed()) return Result.INTERRUPTED
        // Android may return success without removing the task. The receipt
        // below, rather than the transport's exit status, decides what we say.
        dispatch(before)
        return verify(before, allowed, read, delay)
    }

    fun verify(before: PlayerTask, allowed: () -> Boolean, read: () -> String?, delay: () -> Unit): Result {
        var absent = false
        repeat(6) {
            if (!allowed()) return Result.INTERRUPTED
            delay()
            if (!allowed()) return Result.INTERRUPTED
            val sample = read()
            if (!allowed()) return Result.INTERRUPTED
            val current = PlayerTask.find(sample, before.target, before.uid)
            if (current != null && current != before) return Result.CHANGED
            val gone = before.gone(sample)
            if (gone && absent) return Result.CLOSED
            absent = gone
        }
        return Result.UNCONFIRMED
    }
}
