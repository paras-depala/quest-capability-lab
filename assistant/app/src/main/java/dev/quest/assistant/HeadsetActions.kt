package dev.quest.assistant

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.net.Uri
import android.os.BatteryManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import org.json.JSONObject
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean

/** Shared main-thread dispatcher for local model calls and already-approved MCP commands. */
internal class HeadsetActions(private val activity:Activity,private val ownDialog:(AlertDialog)->Unit={}){
    private var messageDialog:AlertDialog?=null
    private val installedApps=InstalledApps(activity)
    fun dismissMessage(){messageDialog?.dismiss();messageDialog=null}
    fun forceStopEligible(target:AppTarget)=installedApps.forceStopEligible(target)
    fun perform(action:DeviceAction,source:String,appScope:AppActionScope?=null,forceStopBackend:String="none"):ActionResult {
        check(Looper.myLooper()==Looper.getMainLooper())
        if(!DeviceTools.valid(action))return ActionResult("rejected","Invalid or unsupported action.")
        if(activity.isFinishing||activity.isDestroyed)return ActionResult("unavailable","The assistant panel is closed.")
        if(DeviceTools.isAppTool(action)&&appScope==null)return ActionResult("unavailable","Installed-app permission was not granted for this native request.")
        return try{
            when(action.name){
                QuestSettingsTool.NAME->{
                    val page=requireNotNull(QuestSettingsTool.target(action.value))
                    ActionResult("unconfirmed",QuestShortcuts.open(activity,page))
                }
                "get_status"->{
                    val battery=(activity.getSystemService(android.content.Context.BATTERY_SERVICE) as? BatteryManager)
                        ?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)?.takeIf{it in 0..100}
                    val data=JSONObject().put("batteryPercent",battery ?: JSONObject.NULL)
                        .put("avatar",AssistantSession.mode).put("movement",AssistantSession.movement)
                        .put("screenCapture",false).put("closeOtherApps",appScope!=null&&forceStopBackend!="none")
                        .put("forceStopBackend",if(appScope!=null)forceStopBackend else "none").put("installedAppTools",appScope!=null)
                    ActionResult("observed","Read current local state.",data)
                }
                "show_message"->{
                    dismissMessage()
                    messageDialog=AlertDialog.Builder(activity).setTitle("Message from "+source)
                        .setMessage(action.value).setPositiveButton("Close",null).create().also{it.show();ownDialog(it)}
                    ActionResult("executed","Message dialog displayed.")
                }
                "select_avatar"->{
                    AssistantSession.selectMode(action.value)
                    if(AssistantSession.mode==action.value)ActionResult("executed","Avatar mode is "+action.value+".")
                    else ActionResult("failed","Avatar selection could not be verified.")
                }
                "open_website"->{
                    activity.startActivity(Intent(Intent.ACTION_VIEW,Uri.parse(DeviceTools.websites.getValue(action.value))))
                    ActionResult("executed","Android accepted the browser launch request. Page loading is not verified.")
                }
                "find_installed_apps"->{
                    if(VoiceUiWords.key(action.value)==VoiceUiWords.key(HeadsetAcceptance.TITLE))
                        ActionResult("unavailable","Acceptance checks is a page inside Quest Assistant. Select Checks in the assistant panel.")
                    else installedApps.find(action.value,requireNotNull(appScope))
                }
                "launch_installed_app","open_app_settings"->{
                    val target=appScope?.get(action.value) ?: return ActionResult("rejected","This package was not uniquely discovered in the current request. Search for the exact app first.")
                    if(action.name=="launch_installed_app")installedApps.launch(target)else installedApps.openSettings(target)
                }
                "stop_avatar_motion"->{
                    AssistantSession.setMotion("Stationary")
                    if(AssistantSession.movement=="Stationary")ActionResult("executed","Movement preference is Stationary.")
                    else ActionResult("failed","Movement setting could not be verified.")
                }
                else->ActionResult("rejected","Unsupported action.")
            }
        }catch(_:Exception){ActionResult("failed","Android could not complete this local action. Check the headset UI before retrying.")}
    }
}

/**
 * Lifecycle-scoped permission/approval gate. All UI and effects are serialized on
 * the main thread. The inference worker waits for a structured result, not a
 * prediction. Pause, cancellation, timeout or permission change prevents new effects.
 */
internal class LocalActionController(
    private val activity:Activity,
    private val actions:HeadsetActions,
    private val voice:VoiceApprovals,
    private val shell:PrivilegedAppControl
){
    private val ui=Handler(Looper.getMainLooper())
    private var visible=false
    private var generation=0L
    private var pending:Request?=null
    private var dialog:AlertDialog?=null
    private data class Request(
        val action:DeviceAction,val generation:Long,val confirm:Boolean,val permitted:()->Boolean,val appScope:AppActionScope?,
        val cancelled:AtomicBoolean,val deadline:Long,val result:CompletableFuture<ActionResult>,val allowForceStop:Boolean,
        val preauthorized:Boolean,
        var spokenDecision:Boolean=false,
        var executing:Boolean=false
    )
    fun onResume(){visible=true}
    fun onPause(){visible=false;generation++;cancelPending("Panel lost foreground permission.")}
    fun cancelPending(reason:String="Stopped by you."){
        pending?.let{r->if(r.executing){r.cancelled.set(true)}else finish(r,ActionResult("cancelled",reason))}
    }
    fun hasPendingAction()=pending!=null
    fun bind(confirm:Boolean,includeApps:Boolean=false,allowForceStop:Boolean=false,preauthorized:Boolean=false,permitted:()->Boolean):NativeExecutor? {
        if(!visible||!permitted())return null
        val captured=generation
        val appScope=if(includeApps)AppActionScope() else null
        return NativeExecutor{action,cancelled->awaitAction(action,captured,confirm,permitted,appScope,cancelled,allowForceStop,preauthorized)}
    }
    private fun allowed(r:Request)=visible&&generation==r.generation&&!activity.isFinishing&&!activity.isDestroyed&&
        !r.cancelled.get()&&!r.result.isDone&&SystemClock.elapsedRealtime()<r.deadline&&r.permitted()
    private fun finish(r:Request,result:ActionResult){
        if(pending===r){
            pending=null
            val previous=dialog;dialog=null
            voice.stopFor(previous);previous?.setOnCancelListener(null);previous?.setOnDismissListener(null);previous?.dismiss()
        }
        r.result.complete(result)
    }
    private fun perform(r:Request){
        if(pending!==r||r.executing)return
        if(!allowed(r)){finish(r,ActionResult("unavailable","Permission ended before execution."));return}
        if(r.action.playback){
            // The media app takes foreground on launch. Retain the original panel
            // generation until dispatch, then wait for the media service itself.
            r.executing=true
            pending=null
            val previous=dialog;dialog=null;voice.stopFor(previous)
            previous?.setOnCancelListener(null);previous?.setOnDismissListener(null);previous?.dismiss()
            val started=AssistantSession.startToolPlayback(r.action,r.spokenDecision,r.cancelled,
                {allowed(r)},{!r.result.isDone&&r.permitted()&&!r.cancelled.get()&&SystemClock.elapsedRealtime()<r.deadline}
            ){result->finish(r,result)}
            if(!started)finish(r,ActionResult("unavailable",(if(r.action.name==YouTubeTool.NAME)"YouTube" else "Stremio 2D")+" or media navigation is unavailable. Playback was not started."))
            return
        }
        if(r.action.name=="force_stop_app"){
            val target=r.appScope?.get(r.action.value)
            if(!r.allowForceStop||!shell.ready()||target==null||!actions.forceStopEligible(target)){
                finish(r,ActionResult("rejected","The app is not eligible for the approved shell operation."));return
            }
            r.executing=true
            val previous=dialog;dialog=null;voice.stopFor(previous)
            previous?.setOnCancelListener(null);previous?.setOnDismissListener(null);previous?.dismiss()
            shell.forceStop(target.packageName,r.cancelled){result->finish(r,result)}
            return
        }
        finish(r,actions.perform(r.action,"Quest Assistant",r.appScope,if(r.allowForceStop&&shell.ready())shell.backend() else "none"))
    }
    private fun present(r:Request){
        if(!allowed(r)){finish(r,ActionResult("unavailable","The initiating panel is no longer permitted to run actions."));return}
        if(pending!=null){finish(r,ActionResult("unavailable","Another local action is awaiting a result."));return}
        if(DeviceTools.isAppTool(r.action)&&r.appScope==null){
            finish(r,ActionResult("unavailable","Installed-app tools are not enabled."));return
        }
        val target=if(r.action.name in setOf("launch_installed_app","open_app_settings","force_stop_app"))r.appScope?.get(r.action.value) else null
        if(r.action.name in setOf("launch_installed_app","open_app_settings","force_stop_app")&&target==null){
            finish(r,ActionResult("rejected","No uniquely discovered app matches this package in the current request."));return
        }
        if(r.action.name=="force_stop_app"&&(!r.allowForceStop||!shell.ready()||target==null||!actions.forceStopEligible(target))){
            finish(r,ActionResult("rejected","Force-stop is not available for this verified app or shell session."));return
        }
        pending=r
        if(!SubmissionPolicy.requiresDeviceApproval(r.confirm,r.action.name=="force_stop_app",r.preauthorized)){perform(r);return}
        val description=if(target!=null)DeviceTools.describe(r.action)+"\\n\\nVerified app: "+target.label else DeviceTools.describe(r.action)
        val d=AlertDialog.Builder(activity).setTitle("Approve native AI action?")
            .setMessage(description+"\\n\\nThis request is from the AI running inside Quest Assistant, not the MCP plugin.")
            .setPositiveButton("Approve"){_,_->perform(r)}
            .setNegativeButton("Deny"){_,_->finish(r,ActionResult("denied","You denied the action."))}
            .setOnCancelListener{finish(r,ActionResult("denied","You dismissed the approval."))}
            .create()
        dialog=d
        d.setOnDismissListener{if(pending===r)finish(r,ActionResult("denied","Approval was closed."))}
        try{voice.show(d,description,{pending===r&&allowed(r)},{r.cancelled.set(true);AssistantSession.cancel();finish(r,ActionResult("cancelled","Stopped by voice."))},
            speakFirst=r.action.playback,markSpoken={r.spokenDecision=true})}catch(_:Exception){finish(r,ActionResult("unavailable","Could not show local approval."))}
    }
    private fun awaitAction(action:DeviceAction,g:Long,confirm:Boolean,permitted:()->Boolean,appScope:AppActionScope?,cancelled:AtomicBoolean,allowForceStop:Boolean,preauthorized:Boolean):ActionResult {
        check(Looper.myLooper()!=Looper.getMainLooper())
        if(!DeviceTools.valid(action)||cancelled.get())return ActionResult("cancelled","Action not started.")
        val timeout=if(action.playback)300_000L else 90_000L
        val r=Request(action,g,confirm,permitted,appScope,cancelled,SystemClock.elapsedRealtime()+timeout,CompletableFuture(),allowForceStop,preauthorized)
        ui.post{present(r)}
        var stopPosted=false
        while(true){
            try{return r.result.get(150,TimeUnit.MILLISECONDS)}
            catch(_:TimeoutException){
                val elapsed=SystemClock.elapsedRealtime()
                if(!stopPosted&&(cancelled.get()||elapsed>=r.deadline)){
                    stopPosted=true
                    ui.post{if(!r.executing)finish(r,ActionResult(if(cancelled.get())"cancelled" else "expired","Approval or execution was stopped.")) else r.cancelled.set(true)}
                }
                if(elapsed>r.deadline+5000L){
                    // Never claim an effect succeeded if the Android main thread cannot confirm it.
                    cancelled.set(true);ui.post{finish(r,ActionResult("unconfirmed","No local result received. Check the headset before retrying."))}
                    return ActionResult("unconfirmed","No local result received. Check the headset before retrying.")
                }
            }catch(_:InterruptedException){
                Thread.currentThread().interrupt();cancelled.set(true)
                ui.post{finish(r,ActionResult("cancelled","Action interrupted."))}
                return ActionResult("unconfirmed","Action interrupted. Check the headset before retrying.")
            }
        }
    }
}
