package dev.quest.assistant

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.AudioPlaybackConfiguration
import android.os.SystemClock

/** Freeze a single comparison at scene startup. Android anonymizes the owner.
 * Compare the player by value AND recheck its attributes on each use. */
internal class RoomMixer<T : Any>(
    before: List<Player<T>>?, ready: List<Player<T>>?, elapsedMs: Long, disabled: Boolean
) {
    data class Player<T>(val key: T, val gameMixer: Boolean, val unknownMedia: Boolean)

    private val mixer = ready?.singleOrNull { !it.gameMixer }?.takeIf { sample ->
        disabled && elapsedMs in 0L..5000L && sample.unknownMedia &&
            before != null && before.all { it.gameMixer && it.key != sample.key }
    }

    val hasCandidate get() = mixer != null

    fun matches(players: List<Player<T>>?, focused: Boolean): Boolean =
        focused && mixer != null && players?.singleOrNull { !it.gameMixer } == mixer
}

/** The Quest SDK may leave its silent OpenSL player started even with scene audio disabled.
 * Keep this inference local to the running room. No UID queries or global media exemptions. */
internal class RoomAudio(context: Context) {
    private val audio = requireNotNull(context.getSystemService(AudioManager::class.java))
    private val started = SystemClock.elapsedRealtime()
    private val before = players()
    @Volatile private var binding: RoomMixer<AudioPlaybackConfiguration>? = null

    private fun players() = runCatching {
        audio.activePlaybackConfigurations.takeUnless { it.isEmpty() && audio.isMusicActive }?.map {
            val attr = it.audioAttributes
            val unknown = attr.contentType == AudioAttributes.CONTENT_TYPE_UNKNOWN
            RoomMixer.Player(it, unknown && attr.usage == AudioAttributes.USAGE_GAME,
                unknown && attr.usage == AudioAttributes.USAGE_MEDIA)
        }
    }.getOrNull()

    @Synchronized fun ready(disabled: Boolean) {
        if (binding == null) binding = RoomMixer(before, players(), SystemClock.elapsedRealtime() - started, disabled)
    }

    fun matches(focused: Boolean): Boolean {
        val known = binding ?: return false
        return focused && known.hasCandidate && known.matches(players(), focused)
    }
}
