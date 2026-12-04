package dev.quest.assistant

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.InputType
import android.util.Base64
import android.view.WindowManager
import android.widget.EditText
import org.json.JSONObject
import java.net.URL
import java.security.SecureRandom
import java.util.concurrent.Executors
import javax.net.ssl.HttpsURLConnection

/**
 * Single explicitly enabled foreground bridge. No service, recording, arbitrary intents,
 * accessibility automation, shell commands, or saved credentials. Every device command
 * requires a separate local approval and a successful one-time server claim.
 */
internal class QuestBridge(
    private val activity: Activity,
    private val onStatus: (String)->Unit,
    private val selectAvatar: (String)->Unit
) {
    companion object {
        private const val BASE = "https://quest-mcp.evilmuffinface.workers.dev"
        private const val DURATION = 600_000L
        private const val POLL_MS = 5_000L
        private val keyPattern = Regex("^[A-Za-z0-9_-]{43}$")
        private val websites = mapOf(
            "chatgpt" to "https://chatgpt.com/",
            "youtube" to "https://www.youtube.com/",
            "meta" to "https://www.meta.com/"
        )
        private fun randomId():String {
            val b=ByteArray(32); SecureRandom().nextBytes(b)
            return Base64.encodeToString(b, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
        }
    }
    private class Run(val key:String,val id:String,val deadline:Long)
    private val ui=Handler(Looper.getMainLooper())
    private val worker=Executors.newSingleThreadExecutor()
    private var active:Run?=null
    private var visible=false
    private var destroyed=false
    private var ready=false
    private var actionInFlight=false
    private var commandId:String?=null
    private var approval:AlertDialog?=null
    private var setup:AlertDialog?=null
    private var messageDialog:AlertDialog?=null
    private var latest="Off"
    private val pollTask=Runnable{active?.let{poll(it)}}

    private fun setStatus(s:String){
        latest=s
        if(!destroyed)onStatus(s)
    }
    private fun usable(r:Run)=!destroyed&&visible&&active===r&&SystemClock.elapsedRealtime()<r.deadline
    fun onVisible(){visible=true}
    fun onHidden(){
        visible=false
        setup?.dismiss(); setup=null
        messageDialog?.dismiss();messageDialog=null
        stop("Off · panel closed")
    }
    fun onDestroy(){
        onHidden();destroyed=true;ui.removeCallbacksAndMessages(null);worker.shutdown()
    }

    fun showSetup(){
        if(!visible||destroyed)return
        if(active!=null){
            AlertDialog.Builder(activity).setTitle("Quest MCP bridge")
                .setMessage("Status: "+latest+"\n\nConnection is temporary (up to 10 minutes). Every action requires your approval on this panel. Closing the panel stops the session.")
                .setPositiveButton("Disconnect"){_,_->stop("Off · disconnected")}
                .setNegativeButton("Close",null).show()
            return
        }
        if(setup?.isShowing==true)return
        val input=EditText(activity).apply{
            hint="DEVICE_KEY (43 characters)"
            inputType=InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            isSingleLine=true; isSaveEnabled=false
            setPadding(32,20,32,20)
        }
        val d=AlertDialog.Builder(activity).setTitle("Enable private bridge for 10 minutes?")
            .setMessage("Enter only your Cloudflare DEVICE_KEY, not your ChatGPT password or owner key. It stays in memory for this session. This allows ChatGPT to request test messages, avatar selection and predefined website launches. No screen, microphone, files or camera access. You approve each action separately.")
            .setView(input).setNegativeButton("Cancel",null).setPositiveButton("Connect",null).create()
        setup=d
        d.setOnDismissListener{input.text?.clear();setup=null}
        d.setOnShowListener{
            d.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
            d.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener{
                val key=input.text.toString().trim()
                if(!keyPattern.matches(key)){input.error="Use the generated 43-character device key";return@setOnClickListener}
                d.dismiss();start(key)
            }
        }
        d.show()
    }
    private fun start(key:String){
        if(!visible||destroyed||active!=null)return
        val r=Run(key,randomId(),SystemClock.elapsedRealtime()+DURATION)
        active=r;ready=false;actionInFlight=false;setStatus("Connecting…")
        worker.execute{
            val result=runCatching{call(r,"start")}
            ui.post{
                if(active!==r)return@post
                if(!usable(r)){stop("Off · session ended");return@post}
                if(result.isFailure){stop("Off · "+safeError(result.exceptionOrNull()));return@post}
                ready=true;setStatus("Connected · approval required");schedule(r,0)
            }
        }
    }
    private fun schedule(r:Run,delay:Long=POLL_MS){
        ui.removeCallbacks(pollTask)
        if(active!==r)return
        if(!usable(r)){stop("Off · session expired");return}
        if(!actionInFlight)ui.postDelayed(pollTask,delay)
    }
    private fun poll(r:Run){
        if(!usable(r)){if(active===r)stop("Off · session expired");return}
        if(!ready||actionInFlight)return
        worker.execute{
            val res=runCatching{call(r,"poll")}
            ui.post{
                if(active!==r)return@post
                if(!usable(r)){stop("Off · session ended");return@post}
                if(res.isFailure){stop("Off · "+safeError(res.exceptionOrNull()));return@post}
                if(!actionInFlight){
                    val p=res.getOrThrow()
                    val cmd=p.optJSONObject("command")
                    if(cmd==null){
                        clearApproval()
                        setStatus("Connected · approval required")
                    }else if(cmd.optString("id")!=commandId){
                        clearApproval();present(r,cmd)
                    }
                    schedule(r)
                }
            }
        }
    }
    private fun clearApproval(){
        val previous=approval
        approval=null;commandId=null
        previous?.setOnCancelListener(null);previous?.dismiss()
    }
    private fun present(r:Run,cmd:JSONObject){
        val id=cmd.optString("id");val type=cmd.optString("type");val value=cmd.optString("value")
        if(!keyPattern.matches(id)||!valid(type,value)){stop("Off · invalid command received");return}
        commandId=id
        setStatus("Connected · approval pending")
        val text=when(type){
            "show_message" -> "Display this message from ChatGPT?\n\n"+value
            "select_avatar" -> "Select the "+value+" avatar mode?"
            "open_website" -> "Open this predefined site in the headset browser?\n\n"+websites[value]
            else -> return
        }
        val d=AlertDialog.Builder(activity).setTitle("Approve Quest action?")
            .setMessage(text+"\n\nThis request came through your private MCP bridge.")
            .setPositiveButton("Approve"){_,_->decide(r,id,type,value,true)}
            .setNegativeButton("Deny"){_,_->decide(r,id,type,value,false)}
            .setOnCancelListener{decide(r,id,type,value,false)}.create()
        approval=d
        if(usable(r))d.show()else stop("Off · session ended")
    }
    private fun valid(type:String,value:String)=when(type){
        "show_message"->value.isNotBlank()&&value.length<=160
        "select_avatar"->value in setOf("Chat","Work")
        "open_website"->websites.containsKey(value)
        else->false
    }
    private fun decide(r:Run,id:String,type:String,value:String,approve:Boolean){
        if(!usable(r)||commandId!=id||actionInFlight)return
        clearApproval();actionInFlight=true;ui.removeCallbacks(pollTask)
        setStatus(if(approve)"Claiming approved action…" else "Denying action…")
        worker.execute{
            val res=runCatching{call(r,"claim",JSONObject().put("id",id).put("approve",approve))}
            ui.post{
                if(active!==r)return@post
                if(!usable(r)){stop("Off · session ended");return@post}
                if(res.isFailure){stop("Off · "+safeError(res.exceptionOrNull()));return@post}
                if(!approve){
                    actionInFlight=false;setStatus("Connected · action denied");schedule(r);return@post
                }
                // Explicit local approval is not enough on its own: the claim must also be granted.
                if(!res.getOrThrow().optBoolean("approved")||!valid(type,value)){
                    stop("Off · command not approved by server");return@post
                }
                val success=runCatching{
                    when(type){
                        "show_message"->{
                            messageDialog?.dismiss()
                            messageDialog=AlertDialog.Builder(activity).setTitle("Message from ChatGPT")
                                .setMessage(value).setPositiveButton("Close",null).create().also{it.show()}
                        }
                        "select_avatar"->selectAvatar(value)
                        "open_website"->activity.startActivity(Intent(Intent.ACTION_VIEW,Uri.parse(requireNotNull(websites[value]))))
                        else->error("Invalid command")
                    }
                }.isSuccess
                worker.execute{
                    val finish=runCatching{call(r,"finish",JSONObject().put("id",id).put("success",success))}
                    ui.post{
                        if(active!==r)return@post
                        if(finish.isFailure){stop("Off · result not confirmed");return@post}
                        actionInFlight=false
                        setStatus(if(success)"Connected · action executed" else "Connected · action failed")
                        schedule(r)
                    }
                }
            }
        }
    }
    private fun stop(reason:String){
        val r=active
        active=null;ready=false;actionInFlight=false;ui.removeCallbacks(pollTask)
        clearApproval()
        if(r!=null&&!worker.isShutdown)worker.execute{runCatching{call(r,"stop")}}
        if(r!=null||latest!=reason)setStatus(reason)
    }
    private class BridgeError(message:String):Exception(message)
    private fun safeError(e:Throwable?):String=if(e is BridgeError)e.message?:"bridge error" else "network or connection error"
    private fun call(r:Run,action:String,body:JSONObject=JSONObject()):JSONObject{
        require(action in setOf("start","poll","claim","finish","stop"))
        val c=URL(BASE+"/device/"+action).openConnection() as HttpsURLConnection
        try{
            c.requestMethod="POST";c.instanceFollowRedirects=false;c.useCaches=false
            c.connectTimeout=7000;c.readTimeout=7000;c.doOutput=true
            c.setRequestProperty("Authorization","Bearer "+r.key)
            c.setRequestProperty("Content-Type","application/json")
            c.setRequestProperty("Accept","application/json")
            val payload=body.put("session",r.id).toString().toByteArray(Charsets.UTF_8)
            c.setFixedLengthStreamingMode(payload.size)
            c.outputStream.use{it.write(payload)}
            val status=c.responseCode
            val stream=if(status in 200..299)c.inputStream else c.errorStream
            val raw=stream?.use{
                val out=java.io.ByteArrayOutputStream();val b=ByteArray(1024)
                while(true){val n=it.read(b);if(n<0)break;if(out.size()+n>8192)throw BridgeError("Oversized response");out.write(b,0,n)}
                out.toString("UTF-8")
            } ?: "{}"
            val result=JSONObject(raw)
            if(status !in 200..299){
                val code=result.optString("error").take(70).replace(Regex("[^A-Za-z0-9_-]"),"_")
                throw BridgeError("HTTP "+status+(if(code.isNotBlank())" · "+code else ""))
            }
            return result
        }finally{c.disconnect()}
    }
}
