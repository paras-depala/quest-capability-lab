package dev.quest.assistant

import android.content.Context
import android.provider.Settings

internal object AndroidBrightness {
    fun read(context:Context):QuestBrightness.State?=runCatching{
        val resolver=context.contentResolver
        val raw=Settings.System.getInt(resolver,Settings.System.SCREEN_BRIGHTNESS)
        val mode=Settings.System.getInt(resolver,Settings.System.SCREEN_BRIGHTNESS_MODE)
        if(raw !in 1..255||mode !in 0..1)return null
        QuestBrightness.State(raw,mode==Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL)
    }.getOrNull()
}
