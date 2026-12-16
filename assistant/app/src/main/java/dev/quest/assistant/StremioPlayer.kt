package dev.quest.assistant

/** Compare successive observations from one Stremio player window. No UI labels are retained. */
internal class StremioPlayer {
    data class Clock(val position: Int, val duration: Int)
    private var previous: Clock? = null
    private var previousAt = 0L
    private var window: Int? = null
    private var nextReveal = 0L
    var reveals = 0
        private set

    // A repeated Up can leave the focus at the same edge of Stremio's overlay.
    // Alternate vertical focus only. Never seek, toggle playback or activate a button.
    val revealDown get() = reveals % 2 == 0

    fun mayReveal(now: Long, stageAt: Long, hidden: Boolean): Boolean =
        hidden && reveals < 5 && now - stageAt in 4500L..56000L && now >= nextReveal

    fun revealed(now: Long) {
        reveals++
        nextReveal = now + 11000L
    }

    fun advancing(id: Int, clock: Clock, now: Long): Boolean {
        val before = previous
        val dt = now - previousAt
        val same = id == window && before != null && clock.duration == before.duration
        val delta = clock.position - (before?.position ?: 0)
        if (!same || delta != 0 || dt > 3500) {
            window = id
            previous = clock
            previousAt = now
        }
        return same && dt in 300L..3500L && delta in 1..4 && delta * 1000L <= dt * 2 + 1000
    }

    companion object {
        fun slider(min:Float,max:Float,current:Float,clock:Clock,seconds:Int):Float? {
            if(!min.isFinite()||!max.isFinite()||!current.isFinite()||min!=0f||max<=0f||
                current !in min..max||seconds !in 0 until clock.duration)return null
            if(kotlin.math.abs(current/max*clock.duration-clock.position)>3f)return null
            return max*(seconds.toFloat()/clock.duration)
        }

        private val stamp = Regex("""(?:(\d{1,2}):)?(\d{1,2}):([0-5]\d)""")
        private val ordinal = Regex("""\b(?:s(\d{1,4}) ?e(\d{1,4})|(\d{1,4})x(\d{1,4})|season (\d{1,4}) episode (\d{1,4}))\b""")
        private val controls = setOf("subtitles", "audio tracks", "playback speed")

        fun clock(labels: List<String>, identified:Boolean=false): Clock? {
            // Tracks without subtitles omit that control. Only accept the reduced
            // control set when this snapshot independently matches the requested title.
            val required=if(identified)controls-"subtitles" else controls
            if (!labels.map(MediaRules::normalized).containsAll(required)) return null
            val times = labels.mapNotNull {
                val match = stamp.matchEntire(it.trim()) ?: return@mapNotNull null
                val (h, m, s) = match.destructured
                if (h.isNotEmpty() && m.toInt() >= 60) return null
                (h.toIntOrNull() ?: 0) * 3600 + m.toInt() * 60 + s.toInt()
            }
            if (times.size != 2 || times[0] >= times[1] || times[1] !in 30..86400) return null
            return Clock(times[0], times[1])
        }

        fun matchesMovie(labels:List<String>,movie:StremioSeries):Boolean {
            val year=movie.movieYear?:return false
            val title=MediaRules.normalized(movie.title)
            val values=labels.map(MediaRules::normalized)
            if(values.any{ordinal.containsMatchIn(it)})return false
            if(values.any{it.startsWith("$title ")&&it.removePrefix("$title ").matches(Regex("[0-9]{4}"))&&it!="$title $year"})return false
            return values.any{it==title||it=="$title $year"}
        }

        fun matches(labels: List<String>, series: StremioSeries, episode: StremioEpisode): Boolean {
            val values = labels.map(MediaRules::normalized)
            val title = MediaRules.normalized(series.title)
            val numbers = values.flatMap { text -> ordinal.findAll(text).map {
                val pair = it.groupValues.drop(1).filter(String::isNotEmpty)
                EpisodeNumber(pair[0].toInt(), pair[1].toInt())
            }.toList() }.toSet()
            if (numbers != setOf(episode.number)) return false
            val name = MediaRules.normalized(episode.title)
            return values.any { text ->
                text == title || (text.startsWith("$title ") &&
                    ordinal.replace(text.removePrefix("$title "), "").trim() in setOf("", name))
            }
        }
    }
}
