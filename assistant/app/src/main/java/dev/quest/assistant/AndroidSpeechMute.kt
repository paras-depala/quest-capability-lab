package dev.quest.assistant

import android.content.Context
import android.media.AudioManager

/** The headset exposes one media mute flag across apps. Never change a volume index. */
internal fun androidSpeechMute(context:Context,event:(String)->Unit):SpeechMediaMute {
    val audio=requireNotNull(context.getSystemService(AudioManager::class.java))
    val stream=AudioManager.STREAM_MUSIC
    return SpeechMediaMute(
        state={SpeechMediaMute.State(audio.isStreamMute(stream),audio.getStreamVolume(stream),
            !audio.isVolumeFixed&&audio.mode==AudioManager.MODE_NORMAL)},
        adjust={mute->audio.adjustStreamVolume(stream,
            if(mute)AudioManager.ADJUST_MUTE else AudioManager.ADJUST_UNMUTE,0)},
        event=event
    )
}
