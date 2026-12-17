package android.media
class AudioAttributes(val usage:Int=1,val contentType:Int=1){
    companion object{const val USAGE_GAME=14;const val CONTENT_TYPE_UNKNOWN=0}
}
class Configuration(val audioAttributes:AudioAttributes)
class AudioManager {
    var isMusicActive=false
    val activePlaybackConfigurations:List<Configuration> get()=
        if(isMusicActive)listOf(Configuration(AudioAttributes())) else emptyList()
}
