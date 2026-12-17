package android.content
open class Context {
    val audio=android.media.AudioManager()
    val power=android.os.PowerManager()
    fun <T> getSystemService(type:Class<T>):T=type.cast(
        when(type){
            android.media.AudioManager::class.java->audio
            android.os.PowerManager::class.java->power
            else->error("Unexpected Android service")
        })
}
