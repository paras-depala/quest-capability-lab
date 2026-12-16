package dev.quest.assistant

/** Keep echo control through short audio stalls. Never grants a playback action. */
internal class PlaybackAudioWindow {
    private var lastAudio:Long?=null
    private var player:PlaybackTarget?=null
    private var resampleAt=0L

    fun clear(){lastAudio=null;player=null;resampleAt=0L}

    fun nearby(now:Long,playing:Boolean,paused:()->PlaybackTarget?,target:()->PlaybackTarget?):Boolean {
        if(playing){
            if(now>=resampleAt){
                player=target()?.takeIf{it.app==MediaApp.STREMIO}
                resampleAt=now+2000L
            }
            lastAudio=now
            return true
        }
        val age=now-(lastAudio?:return false)
        if(age in 0L until 550L)return true
        val previous=player
        if(age in 550L until 12_000L && previous!=null && paused()!=previous && target()==previous)return true
        clear()
        return false
    }
}
