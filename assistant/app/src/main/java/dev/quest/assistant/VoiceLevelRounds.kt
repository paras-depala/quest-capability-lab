package dev.quest.assistant

import kotlin.math.ceil

/** Fixed prompts only. Nothing from the recogniser can become a request or leave the test. */
internal object VoiceLevelRounds {
    val stages=listOf("media","voice","mixed")
    val prompts=listOf("Pause","Resume","Audio tracks","English subtitles")
    // The last clip deliberately tests whether a spoken control in media leaks through.
    val dialogue=listOf("We arrived just before the rain began.",
        "The train was already leaving the station.",
        "Did you see what happened by the river?", "Pause the video.")
    const val FRAMES=175

    data class Reading(val score:Int,val silence:Int,val match:Boolean,val control:Boolean) {
        fun log()="score=$score silence=$silence match="+(if(match)1 else 0)+" control="+(if(control)1 else 0)
    }

    fun grade(trial:Int,value:QuietTranscript?):Reading {
        val target=requireNotNull(MediaConversation.parse(prompts[trial]))
        if(value==null||value.confidence !in 0f..1f||value.noSpeech !in 0f..1f)
            return Reading(-1,-1,false,false)
        // Evaluate only whether the words could name a supported local control.
        // Scores are applied separately so the report can sweep whole percentage points.
        val parsed=ContinuousVoice.localPlayer(QuietTranscript(value.text,.45f,0f))
        return Reading((value.confidence*100).toInt(),ceil(value.noSpeech*100).toInt(),parsed==target,parsed!=null)
    }
}
