package dev.quest.assistant

import android.app.Activity
import android.app.Instrumentation
import android.media.AudioManager
import android.os.Bundle
import android.os.SystemClock

/**
 * Named USB instrumentation job only. Run after the approved update, before opening
 * the panel. No audio output, player interaction, microphone, actions or saved settings.
 * Real stream flag, synthetic onset/quiet frames and synthetic target.
 */
class SpeechMuteCheck : Instrumentation() {
    override fun onCreate(arguments:Bundle?) {
        super.onCreate(arguments)
        if(arguments?.getString("job")!="idle-mute-cycle") {
            finish(Activity.RESULT_CANCELED,Bundle())
            return
        }
        start()
    }

    override fun onStart() {
        val report=Bundle()
        val context=targetContext
        val audio=requireNotNull(context.getSystemService(AudioManager::class.java))
        val stream=AudioManager.STREAM_MUSIC
        val level=audio.getStreamVolume(stream)
        val events=mutableListOf<String>()
        val control=androidSpeechMute(context){events.add(it)}
        val target=PlaybackTarget(MediaApp.STREMIO,"com.stremio.twod",1)
        var result="idle_required"
        try {
            if(level>0&&!audio.isStreamMute(stream)&&!ContinuousVoice.playing(context)&&
                audio.mode==AudioManager.MODE_NORMAL&&!audio.isVolumeFixed) {
                val gate=SpeechMuteGate()
                fun frame(voiced:Boolean) {
                    when(gate.accept(voiced)){
                        true->control.begin(SystemClock.elapsedRealtime(),target)
                        false->control.release()
                        null->Unit
                    }
                }
                repeat(2){frame(true)}
                check(!control.active&&!audio.isStreamMute(stream))
                frame(true)
                val on=control.active&&audio.isStreamMute(stream)
                repeat(11){frame(false)}
                val held=control.active&&audio.isStreamMute(stream)
                frame(false)
                result=if(on&&held&&events==listOf("on","off"))"verified" else "mute_unavailable"
            }
        }catch(_:Exception){result="failed"}
        finally {
            repeat(3){control.release()}
            val restored=!audio.isStreamMute(stream)&&audio.getStreamVolume(stream)==level
            report.putString("mute_cycle",result)
            report.putBoolean("original_level",restored)
            finish(if(restored&&result=="verified")Activity.RESULT_OK else Activity.RESULT_CANCELED, report)
        }
    }
}
