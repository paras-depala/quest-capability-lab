package dev.quest.assistant

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager

/** Called on the main thread after releasing Rosie's temporary speech mute. */
internal object AndroidQuestVolume {
    private val media=AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).build()

    fun run(context:Context,change:LevelChange,verified:()->Unit):String {
        val audio=context.getSystemService(AudioManager::class.java)?:return "Media volume unavailable."
        val stream=AudioManager.STREAM_MUSIC
        return QuestVolume.run(change,read={
            val route=runCatching{audio.getAudioDevicesForAttributes(media).map{it.id}.toSet()}
                .getOrDefault(emptySet())
            QuestVolume.State(audio.getStreamVolume(stream),audio.getStreamMinVolume(stream),
                audio.getStreamMaxVolume(stream),audio.isStreamMute(stream),audio.isVolumeFixed,
                audio.mode==AudioManager.MODE_NORMAL,route)
        },setVolume={level->audio.setStreamVolume(stream,level,0)},
            mute={muted->audio.adjustStreamVolume(stream,
                if(muted)AudioManager.ADJUST_MUTE else AudioManager.ADJUST_UNMUTE,0)},verified=verified)
    }
}
