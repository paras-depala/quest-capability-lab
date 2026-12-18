package dev.quest.assistant

import android.view.accessibility.AccessibilityNodeInfo as Node

internal const val PKG="com.stremio.twod"
internal class FakePackageManager {
    data class Info(val versionName:String)
    var version="2.1.5"
    fun getPackageInfo(name:String,flags:Int):Info{check(name==PKG&&flags==0);return Info(version)}
}
internal class MediaNavigationService:android.content.Context(){
    var window=10
    var front=true
    val packageManager=FakePackageManager()
    lateinit var read:()->Node?
    lateinit var perform:(String)->Boolean
    val systemActions=listOf(1,16,17).map(Node::AccessibilityAction)
    fun getRootInActiveWindow(flags:Int):Node?{check(flags==0);return read()}
    fun activePlaybackTarget()=if(front)PlaybackTarget(MediaApp.STREMIO,PKG,window) else null
    fun clearCache()=Unit
    fun performGlobalAction(id:Int)=perform(when(id){1->"back";16,17->"reveal";else->error("Unexpected key")})
}
internal class Target(val packageName:String=PKG)
internal class InstalledApps(val service:MediaNavigationService){
    class Launch(val target:Target?)
    fun mediaLauncher(app:MediaApp,only2D:Boolean):Launch{
        check(app==MediaApp.STREMIO&&only2D)
        return Launch(Target())
    }
}
internal enum class StremioPage{BOARD}
internal object StremioLinks{
    enum class Dispatch{DISPATCHED,REJECTED}
    private fun send(s:MediaNavigationService,t:Target,key:String):Dispatch{
        check(t.packageName==PKG)
        return if(s.perform(key))Dispatch.DISPATCHED else Dispatch.REJECTED
    }
    fun open(s:MediaNavigationService,t:Target,p:StremioPage):Dispatch{
        check(p==StremioPage.BOARD);return send(s,t,"home")
    }
    fun openEpisode(s:MediaNavigationService,t:Target,id:String,number:EpisodeNumber?):Dispatch{
        check(id=="tt0000001"&&number==null)
        return send(s,t,"episodes")
    }
}
// Out-of-scope integrations fail loudly. No model, catalogue or launcher call in a replay.
internal object HeadsetAcceptance { const val TITLE="Acceptance checks" }
internal object YouTubeTool {
    class Target {
        val creator:String? get()=error("Unexpected YouTube creator lookup")
        fun matches(title:String,channel:String):Boolean=error("Unexpected model search")
    }
}
// The room fixture has no media intent. All other unmodelled title lookups still fail.
private fun noMediaIntent(text: String): MediaRequest? {
    check(text in setOf("Tell me about the moon", "And its gravity")) { "Unexpected title lookup" }
    return null
}
internal object MovieTool { fun local(text:String):MediaRequest?=noMediaIntent(text) }
internal object EpisodeTool {
    fun local(text:String):MediaRequest?=noMediaIntent(text)
    fun candidate(text:String):Boolean=error("Unexpected title matching")
    fun hasOrdinal(text:String):Boolean=error("Unexpected title matching")
}
internal object InstalledAppSearch { fun normalized(label:String):String=error("Unexpected launcher search") }
