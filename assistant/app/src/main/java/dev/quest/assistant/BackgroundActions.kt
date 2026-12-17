package dev.quest.assistant

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean

/** A background turn cannot show dialogs, change grants, inspect arbitrary windows or run shell commands. */
internal class BackgroundActions(context:Context,private val text:String,private val active:()->Boolean):NativeExecutor {
    fun stillActive()=active()&&epoch==AssistantSession.nativePermissionEpoch&&thread==AssistantSession.activeThreadId()&&owner==AssistantSession.account?.id
    private val apps=InstalledApps(context)
    private val targets=AppActionScope()
    private val main=Handler(Looper.getMainLooper())
    private val epoch=AssistantSession.nativePermissionEpoch
    private val thread=AssistantSession.activeThreadId()
    private val owner=AssistantSession.account?.id
    override fun execute(action:DeviceAction,cancelled:AtomicBoolean):ActionResult {
        val result=CompletableFuture<ActionResult>()
        val until=SystemClock.elapsedRealtime()+if(action.playback)300_000L else 15_000L
        val session=AssistantSession
        fun valid()=active()&&!cancelled.get()&&!result.isDone&&SystemClock.elapsedRealtime()<until&&
            session.busy&&session.creditsVerified&&session.appsPreauthorized&&(!action.playback||session.mediaAllowed)&&session.policy=="optional"&&
            epoch==session.nativePermissionEpoch&&thread==session.activeThreadId()&&owner==session.account?.id
        val unavailable=ActionResult("unavailable","This request needs the active Assistant panel or session permissions.")
        main.post {
            try {
                if(!valid()||!DeviceTools.valid(action)){result.complete(unavailable);return@post}
                if(action.playback){
                    if(!session.startToolPlayback(action,false,cancelled,::valid,::valid){result.complete(it)})
                        result.complete(ActionResult("unavailable","The requested app or media service was unavailable."))
                    return@post
                }
                val words=MediaRules.normalized(text)
                val launch=Regex("""^(?:please )?(?:open|launch|start) (.+)$""").matchEntire(words)?.groupValues?.get(1)
                val value=when(action.name){
                    QuestSettingsTool.NAME -> {
                        val page=QuestSettingsTool.target(action.value)
                        if(page!=null&&action.value in QuestSettingsTool.pages(text)&&valid())
                            MediaNavigation.openQuestPage(page)?.let{ActionResult("unconfirmed",it)}?:unavailable
                        else unavailable
                    }
                    "find_installed_apps" -> if(launch!=null&&MediaRules.normalized(action.value) in launch)
                        apps.find(action.value,targets) else unavailable
                    "launch_installed_app" -> targets.get(action.value)?.takeIf{launch!=null&&valid()}?.let(apps::launch)?:unavailable
                    "get_status" -> ActionResult("observed","Current assistant mode is "+session.mode+".")
                    else -> unavailable
                }
                result.complete(value)
            }catch(_:Exception){result.complete(unavailable)}
        }
        while(!cancelled.get()&&SystemClock.elapsedRealtime()<until){
            try{return result.get(200,TimeUnit.MILLISECONDS)}
            catch(_:TimeoutException){continue}
            catch(_:InterruptedException){Thread.currentThread().interrupt();break}
        }
        result.complete(ActionResult("cancelled","Background operation ended."))
        return result.getNow(unavailable)
    }
}
