package dev.quest.assistant

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * One shared local intelligence/session for both avatars. UI changes are made on
 * the main thread; all OAuth and inference work is serialized. Nothing starts
 * inference, records audio or executes an operation on its own.
 */
internal object AssistantSession {
    private lateinit var app: Context
    private lateinit var client: PlanClient
    private lateinit var historyStore: ProtectedStore
    private lateinit var prefs: android.content.SharedPreferences
    private val worker=Executors.newSingleThreadExecutor()
    private val ui=Handler(Looper.getMainLooper())
    private val watchers=mutableSetOf<()->Unit>()
    @Volatile var mode="Chat"; private set
    @Volatile var movement="Stationary"; private set
    @Volatile var reaction="Wave"; private set
    @Volatile var cooldownMs=1000L; private set
    var policy: String?=null; private set
    var microphoneAllowed=false; private set
    @Volatile var roomAllowed=false; private set
    var speakReplies=false; private set
    var retainHistory=true; private set
    var creditsVerified=false; private set
    var account:PlanClient.Profile?=null; private set
    var accounts:List<PlanClient.Profile> = emptyList(); private set
    var models:List<PlanClient.Model> = emptyList(); private set
    var selectedModel:String?=null; private set
    var effort="default"; private set
    var status="Connect your ChatGPT account to begin."; private set
    var busy=false; private set
    var draftAnswer=""; private set
    var lastReply=""; private set
    var replySerial=0L; private set
    private var history=JSONArray()
    private var auth:PlanClient.Pending?=null
    private var cancelAuthRequested=false
    private var stop:AtomicBoolean?=null
    private var operation=0L
    private var initialized=false

    fun init(context:Context) {
        if(initialized)return
        app=context.applicationContext
        prefs=app.getSharedPreferences("assistant_settings",Context.MODE_PRIVATE)
        client=PlanClient(app)
        historyStore=ProtectedStore(app,"quest_assistant_history_v1","history")
        mode=prefs.getString("mode","Chat")?.takeIf{it in listOf("Chat","Work")} ?: "Chat"
        movement=prefs.getString("movement","Stationary")?.takeIf{it in listOf("Stationary","Follow","Patrol")} ?: "Stationary"
        reaction=prefs.getString("reaction","Wave")?.takeIf{it in listOf("Wave","Pulse","None")} ?: "Wave"
        cooldownMs=prefs.getLong("cooldown",1000L).coerceIn(0L,180_000L)
        initialized=true
        try { loadAccount() } catch(_:Exception){status="Could not read protected account data. No request will be sent."}
    }
    fun subscribe(listener:()->Unit){watchers.add(listener);listener()}
    fun unsubscribe(listener:()->Unit){watchers.remove(listener)}
    private fun changed(){watchers.toList().forEach{it()}}
    private fun notice(text:String){status=text;changed()}
    fun selectMode(value:String){if(value !in listOf("Chat","Work"))return;mode=value;prefs.edit().putString("mode",value).apply();changed()}
    fun configure(approval:String,mic:Boolean,room:Boolean,speak:Boolean,remember:Boolean) {
        policy=if(approval=="optional")"optional" else "always"
        microphoneAllowed=mic;roomAllowed=room;speakReplies=speak;retainHistory=remember
        changed()
    }
    fun setMotion(value:String) { if(value in listOf("Stationary","Follow","Patrol")){movement=value;prefs.edit().putString("movement",value).apply();changed()} }
    fun setReaction(value:String,ms:Long){
        if(value in listOf("Wave","Pulse","None")){
            reaction=value;cooldownMs=ms.coerceIn(0L,180_000L)
            prefs.edit().putString("reaction",value).putLong("cooldown",cooldownMs).apply();changed()
        }
    }
    fun chooseModel(id:String){if(!busy&&models.any{it.id==id}){selectedModel=id;changed()}}
    fun chooseEffort(value:String){if(!busy&&value in listOf("default","low","medium","high","xhigh")){effort=value;changed()}}
    fun allowIncludedUsage(checked:Boolean){creditsVerified=checked&&account?.enabled==true;changed()}
    fun report(text:String)=notice(text)
    private fun error(e:Exception):String=if(e is PlanClient.ClientError)e.message ?: "Request stopped." else "Operation stopped ("+e.javaClass.simpleName+"). No paid fallback."
    private fun loadAccount() {
        accounts=client.listProfiles();account=client.current();models=emptyList();selectedModel=null;creditsVerified=false
        history=account?.id?.let{historyStore.read().optJSONArray(it)} ?: JSONArray()
        lastReply="";draftAnswer=""
        status=when{
            account==null->"Connect your ChatGPT account to begin."
            account?.enabled==true->"Connected. Confirm included-usage settings, then load your available models."
            else->"Identity saved, but plan sharing is not enabled. Reconnect or open official ChatGPT."
        }
    }
    fun signIn(reuse:String?, launch:(Uri)->Unit) {
        if(busy)return
        val attempt=++operation
        cancelAuthRequested=false
        busy=true;status="Opening the official OpenAI authorization page…";changed()
        worker.execute {
            try {
                val p=client.begin(reuse)
                ui.post {
                    if(attempt!=operation||cancelAuthRequested){p.cancel();return@post}
                    auth=p
                    status="Complete sign-in and plan consent in the browser, then return to Quest Assistant."
                    changed()
                    try{launch(p.browserUrl)}catch(_:Exception){p.cancel()}
                }
                client.finish(p)
                ui.post {
                    if(attempt==operation){
                        auth=null;busy=false
                        try{loadAccount();changed()}catch(_:Exception){notice("Protected account data could not be loaded.")}
                    }
                }
            }catch(e:Exception){ui.post{if(attempt==operation){auth=null;busy=false;notice(error(e))}}}
        }
    }
    fun switchAccount(id:String) {
        if(busy)return
        try{client.select(id);loadAccount();changed()}catch(e:Exception){notice(error(e))}
    }
    fun signOut(){
        if(busy)return
        busy=true;creditsVerified=false;changed()
        worker.execute {
            try{
                val remote=client.signOut()
                ui.post{busy=false;loadAccount();notice(if(remote)"Signed out locally and renewable session revoked." else "Signed out locally. Remote revocation was not confirmed; disconnect the app in ChatGPT Settings.")}
            }catch(e:Exception){ui.post{busy=false;notice(error(e))}}
        }
    }
    fun refreshModels() {
        if(busy)return
        if(account?.enabled!=true){notice("Authorize ChatGPT plan usage first.");return}
        busy=true;status="Discovering models allowed by your account…";changed()
        worker.execute{
            try{
                val list=client.models()
                ui.post{busy=false;models=list;selectedModel=list.firstOrNull()?.id
                    notice(if(list.isEmpty())"No supported models returned. Open official ChatGPT." else "Available models loaded. Select one to use.")}
            }catch(e:Exception){ui.post{busy=false;models=emptyList();selectedModel=null;notice(error(e))}}
        }
    }
    fun historyText():String {
        val out=StringBuilder()
        for(i in 0 until history.length()){
            val row=history.optJSONObject(i) ?: continue
            val role=if(row.optString("role")=="user")"You" else row.optString("avatar","Assistant")
            out.append(role).append(":\n").append(row.optString("content")).append("\n\n")
        }
        if(draftAnswer.isNotBlank())out.append(mode).append(" · streaming (not yet saved):\n").append(draftAnswer)
        return out.toString().takeLast(70_000).ifBlank{"Choose an avatar, enter a message and send. Your local history is shared by Chat and Work."}
    }
    fun clearHistory(){
        if(busy)return
        history=JSONArray();draftAnswer="";lastReply=""
        try{account?.id?.let{val all=historyStore.read();all.remove(it);historyStore.write(all)};notice("Local conversation cleared. Official ChatGPT history is unchanged.")}
        catch(e:Exception){notice(error(e))}
    }
    fun send(text:String):Boolean {
        val prompt=text.trim()
        if(busy||prompt.isBlank()||prompt.length>24_000)return false
        if(policy==null){notice("Choose a session approval policy first.");return false}
        if(account?.enabled!=true||!creditsVerified){notice("Confirm plan permission and that paid-credit use is disabled before sending.");return false}
        val model=selectedModel?.takeIf{id->models.any{it.id==id}}
        if(model==null){notice("Load and select a model first.");return false}
        if(!SubmissionPolicy.canSend(policy,account?.enabled==true,creditsVerified,true,busy,prompt))return false
        val persona=mode; val selectedEffort=effort
        val currentAccount=account?.id ?: return false
        val past=JSONArray()
        for(i in maxOf(0,history.length()-20) until history.length()){
            val row=history.optJSONObject(i) ?: continue
            past.put(JSONObject().put("role",row.optString("role")).put("content",row.optString("content").take(40_000)))
        }
        past.put(JSONObject().put("role","user").put("content",prompt))
        val instruction=if(persona=="Work")
            "You are the Work specialist in a personal mixed reality assistant. Produce practical, complete text deliverables, plans and code. Explain limitations. No external tools, file modification, payments, account actions or computer control are available. Never claim to have performed them."
        else "You are the conversational Chat companion in a personal mixed reality assistant. Be helpful, clear and natural. No external tools, payments or computer control are available. Never claim to perform them."
        val cancelled=AtomicBoolean(false);stop=cancelled;val attempt=++operation
        busy=true;draftAnswer="";status=persona+" is thinking…";changed()
        worker.execute {
            try {
                var lastUpdate=0L
                val stream=StringBuilder()
                val answer=client.respond(model,selectedEffort,instruction,past,cancelled){delta->
                    stream.append(delta)
                    val now=android.os.SystemClock.elapsedRealtime()
                    if(now-lastUpdate>=140){
                        lastUpdate=now;val snapshot=stream.toString()
                        ui.post{if(attempt==operation&&!cancelled.get()){draftAnswer=snapshot;changed()}}
                    }
                }
                ui.post {
                    if(attempt!=operation||cancelled.get()||account?.id!=currentAccount)return@post
                    busy=false;stop=null;draftAnswer=""
                    val rows=JSONArray()
                    for(i in maxOf(0,history.length()-18) until history.length())rows.put(history.get(i))
                    rows.put(JSONObject().put("role","user").put("content",prompt))
                    rows.put(JSONObject().put("role","assistant").put("avatar",persona).put("content",answer))
                    history=rows;lastReply=answer;replySerial++
                    var storageWarning=""
                    if(retainHistory)try{val all=historyStore.read();all.put(currentAccount,history);historyStore.write(all)}catch(_:Exception){storageWarning=" History could not be saved."}
                    notice("Completed using the selected ChatGPT plan connection."+storageWarning)
                }
            }catch(e:Exception){ui.post{if(attempt==operation){busy=false;stop=null;draftAnswer="";notice(if(cancelled.get())"Cancelled. Partial reply not saved." else error(e))}}}
        }
        return true
    }
    fun cancel(){
        cancelAuthRequested=true
        auth?.cancel()
        stop?.set(true);client.cancelResponse()
        if(busy)notice("Stopping current operation…")
    }
}
