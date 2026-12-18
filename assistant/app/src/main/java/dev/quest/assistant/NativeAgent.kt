package dev.quest.assistant

import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import java.util.concurrent.atomic.AtomicBoolean

/** The only operations that may be proposed by the model. No arbitrary intents, URLs or code. */
internal data class DeviceAction(val name:String,val value:String="",val episode:EpisodeNumber?=null,val spoken:Boolean=false,val year:Int?=null,
                                 val creator:String?=null,val exactTitle:Boolean=false){
    val playback get()=name==EpisodeTool.NAME||name==MovieTool.NAME||name==YouTubeTool.NAME
}

internal object DeviceTools {
    const val NAMESPACE="quest"
    val websites=mapOf("chatgpt" to "https://chatgpt.com/", "youtube" to "https://www.youtube.com/", "meta" to "https://www.meta.com/")
    private val args=mapOf("get_status" to "", "show_message" to "message", "select_avatar" to "avatar",
        "open_website" to "site", "stop_avatar_motion" to "", "find_installed_apps" to "query",
        "launch_installed_app" to "package", "open_app_settings" to "package", "force_stop_app" to "package")
    fun isAppTool(action:DeviceAction)=action.name in setOf(EpisodeTool.NAME,MovieTool.NAME,YouTubeTool.NAME,QuestSettingsTool.NAME,"find_installed_apps","launch_installed_app","open_app_settings","force_stop_app")
    fun valid(action:DeviceAction):Boolean=when(action.name){
        QuestSettingsTool.NAME->QuestSettingsTool.target(action.value)!=null&&action.episode==null&&
            action.year==null&&action.creator==null&&!action.exactTitle
        YouTubeTool.NAME->action.episode==null&&action.year==null&&YouTubeTool.valid(action.value,action.creator)
        MovieTool.NAME->action.episode==null&&MovieTool.validYear(action.year)&&EpisodeTool.validTitle(action.value)
        EpisodeTool.NAME->action.year==null&&EpisodeTool.validTitle(action.value)&&action.episode?.let{it.season in 1..9999&&it.episode in 1..9999}==true
        "get_status","stop_avatar_motion"->action.value.isEmpty()
        "show_message"->action.value.isNotBlank()&&action.value.length<=160&&
            action.value.none{it.isISOControl()&&it!='\n'&&it!='\t'}
        "select_avatar"->action.value in setOf("Chat","Work")
        "open_website"->websites.containsKey(action.value)
        "find_installed_apps"->InstalledAppSearch.validQuery(action.value)
        "launch_installed_app","open_app_settings"->InstalledAppSearch.validPackage(action.value)
        "force_stop_app"->ShellAppPolicy.allowedName(action.value)
        else->false
    }
    fun bridgeAction(name:String,value:String):DeviceAction? =
        DeviceAction(name,value).takeIf{it.name in setOf("show_message","select_avatar","open_website")&&valid(it)}

    fun describe(action:DeviceAction):String=when(action.name){
        QuestSettingsTool.NAME->"Request the "+action.value+" page in Quest settings? No settings will be changed."
        YouTubeTool.NAME->"Play "+action.value+(action.creator?.let{" by "+it}?:"")+" on YouTube?"
        MovieTool.NAME->"Play the movie "+action.value+(action.year?.let{" ($it)"}?:"")+" in Stremio 2D?"
        EpisodeTool.NAME->"Play "+action.value+" "+action.episode?.label+" in Stremio 2D?"
        "get_status"->"Read battery percentage, current avatar and its movement setting. No screen or account information."
        "show_message"->"Display this message on your headset:\n\n"+action.value
        "select_avatar"->"Select the "+action.value+" avatar mode."
        "open_website"->"Open the following fixed website in the system browser:\n\n"+websites[action.value]
        "stop_avatar_motion"->"Set avatar movement to Stationary."
        "find_installed_apps"->"Search OS-visible installed launcher entries for: "+action.value+". Matching app labels and package IDs will be sent to the AI for this request."
        "launch_installed_app"->"Launch the installed app with package "+action.value+". No browser or store fallback."
        "open_app_settings"->"Open system settings for "+action.value+". No settings will be changed and the app will not be closed."
        "force_stop_app"->"Force-stop the installed app "+action.value+". This may interrupt playback or discard unsaved work. The app may need to be relaunched."
        else->"Unsupported action."
    }
    fun definitions(includeApps:Boolean=false,includeForceStop:Boolean=false,preauthorized:Boolean=false,background:Boolean=false,
                    mediaChoice:String?=null,settingsPages:List<String> = emptyList(),includeMedia:Boolean=true):JSONArray {
        fun schema(key:String="",values:List<String>?=null):JSONObject {
            val props=JSONObject();val required=JSONArray()
            if(key.isNotEmpty()){
                val field=JSONObject().put("type","string")
                if(values!=null)field.put("enum",JSONArray(values))
                if(key=="message")field.put("description","Plain text of 1 to 160 characters.")
                props.put(key,field);required.put(key)
            }
            return JSONObject().put("type","object").put("properties",props)
                .put("required",required).put("additionalProperties",false)
        }
        fun tool(name:String,description:String,parameters:JSONObject)=JSONObject()
            .put("type","function").put("name",name).put("description",description)
            .put("parameters",parameters).put("strict",true)
        val functions=JSONArray()
            .put(tool("get_status","Read actual headset battery, active avatar, movement preference and the current request's app-control availability/backend. No screen or account data.",schema()))
            .put(tool("show_message","Display a short plain-text message as a local dialog. Only call when the user requests a visible message.",schema("message")))
            .put(tool("select_avatar","Select the local Chat or Work avatar. This is not official ChatGPT Work mode.",schema("avatar",listOf("Chat","Work"))))
            .put(tool("open_website","Ask Android to open one of these fixed websites. Does not verify webpage loading. Cannot close other apps.",schema("site",websites.keys.toList())))
            .put(tool("stop_avatar_motion","Set the local avatar movement preference to Stationary.",schema()))
        if(includeApps){
            if(includeMedia)functions.put(EpisodeTool.definition()).put(MovieTool.definition()).put(YouTubeTool.definition())
            functions.put(tool("find_installed_apps","Search the headset's OS-visible installed app launcher entries by specific app name, such as YouTube or StreamYard, or exact package ID. Stremio and Stremio 2D both require com.stremio.twod. Never substitute a different package. Do not search unrelated applications. Does not reveal running apps, screen or browser tabs. Returns selectable:true only for a unique match.",schema("query")))
                .put(tool("launch_installed_app","Launch a real installed app using the exact package identifier of a selectable:true match returned by find_installed_apps earlier in THIS request. Never guess a package, choose an ambiguous match, substitute a website or open an app store. Success confirms only that the OS accepted the launcher request.",schema("package")))
                .put(tool("open_app_settings","Open the system app details/settings for a selectable:true package discovered earlier in THIS request, only when the user explicitly wants app settings or agrees to a manual app-management step. Does NOT close, force stop or change settings.",schema("package")))
        }
        if(includeApps&&includeForceStop)functions.put(tool("force_stop_app","Force-stop a real installed non-system app through the verified Wireless ADB or optional Shizuku backend. Shizuku is not required for Wireless ADB. Requires a selectable:true package found earlier in this request. "+(if(preauthorized)"The user pre-authorized supported native actions for this session." else "Separate user approval is required.")+" May interrupt playback or unsaved work. Do not use for browser tabs or system apps. Reports command result, not independently verified window state.",schema("package")))
        if(background){
            val allowed=setOf("get_status","find_installed_apps","launch_installed_app",YouTubeTool.NAME,EpisodeTool.NAME,MovieTool.NAME)
            for(i in functions.length()-1 downTo 0)if(functions.getJSONObject(i).getString("name") !in allowed)functions.remove(i)
        }
        if(includeApps&&includeMedia&&mediaChoice!=null){
            // No other effect is allowed while resolving a contextual command.
            while(functions.length()>0)functions.remove(0)
            functions.put(tool("current_media","Only for the user's current media instruction. Never for quoted dialogue, questions or negation. The headset binds the current target and arguments.",schema("action",listOf(mediaChoice))))
        }else if(settingsPages.isNotEmpty()){
            while(functions.length()>0)functions.remove(0)
            if(includeApps&&settingsPages.all{QuestSettingsTool.target(it)!=null})
                functions.put(tool(QuestSettingsTool.NAME,QuestSettingsTool.INSTRUCTIONS,schema("page",settingsPages)))
        }
        return JSONArray().put(JSONObject().put("type","namespace").put("name",NAMESPACE)
            .put("description","Explicitly permitted local Quest Assistant actions. No screen capture, arbitrary input, payments or arbitrary shell access. Force-stop is available only when its explicit tool is present.")
            .put("tools",functions))
    }
    fun completedName(item:JSONObject):String? {
        if(item.optString("type")!="function_call")return null
        val namespace=item.optString("namespace","")
        val rawName=item.optString("name")
        // Providers may omit the optional namespace field when the name is unique.
        if(namespace.isNotEmpty()&&namespace!=NAMESPACE)return null
        val name=if(namespace.isEmpty()&&rawName.startsWith("$NAMESPACE."))rawName.removePrefix("$NAMESPACE.") else rawName
        if(item.optBoolean("async",false))return null
        if(item.optJSONObject("caller")?.optString("type")?.let{it!="direct"}==true)return null
        val status=item.optString("status","")
        if(status.isNotEmpty()&&status!="completed")return null
        return name
    }
    fun arguments(item:JSONObject):JSONObject? {
        val raw=item.opt("arguments") as? String ?: return null
        if(raw.length>2048)return null
        val arguments=try{
            val tokener=JSONTokener(raw)
            val obj=tokener.nextValue() as? JSONObject ?: return null
            if(tokener.nextClean()!='\u0000')return null
            obj
        }catch(_:Exception){return null}
        return arguments
    }
    fun parse(item:JSONObject):DeviceAction? {
        val name=completedName(item)?:return null
        val key=args[name]?:return null
        val arguments=arguments(item)?:return null
        val value=if(key.isEmpty()){
            if(arguments.length()!=0)return null
            ""
        }else{
            if(arguments.length()!=1||!arguments.has(key))return null
            arguments.opt(key) as? String ?: return null
        }
        return DeviceAction(name,value).takeIf(::valid)
    }
}

internal data class ActionResult(val status:String,val detail:String,val data:JSONObject?=null) {
    fun json():JSONObject=JSONObject().put("status",status).put("detail",detail).also{data?.let{d->it.put("data",d)}}
    val successful:Boolean get()=status=="executed"||status=="observed"
    fun audit(action:DeviceAction):String {
        val target=when(action.name){
            "show_message"->" \""+action.value+"\""
            "select_avatar","open_website","find_installed_apps","launch_installed_app","open_app_settings","force_stop_app"->" "+action.value
            else->""
        }
        return action.name+target+": "+status+" — "+detail+(data?.let{" "+it.toString()} ?: "")
    }
}
internal data class ModelTurn(val text:String,val output:JSONArray)
internal data class AgentAnswer(val text:String,val hasToolResults:Boolean,val episodeReceipt:Boolean?=null,
                               val episodePlaying:Boolean=false,val mediaChoice:String?=null)
internal fun interface NativeExecutor {
    fun execute(action:DeviceAction,cancelled:AtomicBoolean):ActionResult
}

/**
 * Stateless Responses API loop. Only completed output items are dispatched.
 * All original output items, including encrypted reasoning, are replayed before
 * the matching function_call_output. No automatic retry of effects.
 */
internal object NativeAgent {
    const val MAX_ACTIONS=4
    private val validId=Regex("^[A-Za-z0-9_.-]{1,64}$")
    // Android's JSONObject can silently replace duplicate keys. The only permitted
    // argument is a plain, lower-case page ID in a single-field JSON object.
    // Keep settings parsing isolated from initialization of every other tool.
    private val settingsArgument by lazy { Regex("""\s*\{\s*"page"\s*:\s*"([a-z]+)"\s*\}\s*""") }
    private fun settingsPage(item:JSONObject):String? {
        val id=item.opt("call_id") as? String?:return null
        if(!validId.matches(id)||DeviceTools.completedName(item)!=QuestSettingsTool.NAME)return null
        if(item.has("caller")&&item.optJSONObject("caller")?.opt("type")!="direct")return null
        val raw=item.opt("arguments") as? String?:return null
        return if(raw.length>2048)null else settingsArgument.matchEntire(raw)?.groupValues?.get(1)
    }
    fun run(initial:JSONArray,cancelled:AtomicBoolean,request:(JSONArray)->ModelTurn,
            executor:NativeExecutor,episodeScope:EpisodeTool.Scope?=null,mediaChoice:String?=null,
            settingsPages:List<String> = emptyList(),onStatus:(String)->Unit={}):AgentAnswer {
        val input=JSONArray(initial.toString())
        // A literal launch or close has a known destination. Model-proposed
        // discovery and effects must stay bound to that app in every round.
        val userText=initial.optJSONObject(initial.length()-1)?.takeIf{it.optString("role")=="user"}
            ?.opt("content") as? String
        val stremioAction=when {
            userText==null -> null
            MediaLaunch.parse(userText)?.app==MediaApp.STREMIO -> "launch_installed_app"
            DirectClose.target(userText)==MediaApp.STREMIO_2D_PACKAGE -> "force_stop_app"
            else -> null
        }
        val usedIds=mutableSetOf<String>()
        val audit=mutableListOf<String>()
        fun result(text:String):AgentAnswer {
            val appendix=if(audit.isEmpty())"" else "\n\nDevice execution record (generated locally):\n"+audit.joinToString("\n"){ "• "+it }
            return AgentAnswer(text.ifBlank{"No final model text was returned."}+appendix,audit.isNotEmpty())
        }
        try{
            for(round in 0..MAX_ACTIONS){
                if(cancelled.get()){
                    if(audit.isEmpty())throw IllegalStateException("Cancelled")
                    return result("Stopped by you. The actions recorded below have not been undone.")
                }
                onStatus(if(round==0)"Waiting for ChatGPT…" else "Checking actual action result…")
                val turn=request(input)
                if(cancelled.get()){
                    if(audit.isEmpty())throw IllegalStateException("Cancelled")
                    return result("Stopped by you. The actions recorded below have not been undone.")
                }
                val calls=mutableListOf<JSONObject>()
                for(i in 0 until turn.output.length()){
                    val item=turn.output.optJSONObject(i) ?: return result("Stopped: invalid model output. No further actions were run.")
                    when(item.optString("type")){
                        "function_call"->calls.add(item)
                        "reasoning","message"->Unit
                        else->return result("Stopped: an unsupported model output was received. No further actions were run.")
                    }
                }
                if(mediaChoice!=null){
                    val item=calls.singleOrNull()
                    val args=item?.let{DeviceTools.arguments(it)}
                    val prompt=initial.optJSONObject(initial.length()-1)
                    if(round!=0||item==null||!validId.matches(item.optString("call_id"))||
                        DeviceTools.completedName(item)!="current_media"||args==null||args.length()!=1||
                        args.opt("action")!=mediaChoice||prompt==null||prompt.optString("role")!="user"||
                        MediaConversation.proposal(prompt.optString("content"))?.first!=mediaChoice)
                        return result("I couldn't confirm that media command. Which action did you want?")
                    return AgentAnswer("",false,mediaChoice=mediaChoice)
                }
                // This tool is absent from the general parser. Only the current user turn
                // may name its destination, and the local receipt ends the entire request.
                if(settingsPages.isNotEmpty()){
                    val user=initial.optJSONObject(initial.length()-1)
                    val prompt=user?.opt("content") as? String
                    val page=calls.singleOrNull()?.let(::settingsPage)
                    if(round!=0||episodeScope?.clarification!=null||page==null||page !in settingsPages||
                        prompt==null||user?.optString("role")!="user"||QuestSettingsTool.pages(prompt)!=settingsPages)
                        return result("Which Quest settings page would you like?")
                    if(cancelled.get())return result("Stopped by you.")
                    val actual=executor.execute(DeviceAction(QuestSettingsTool.NAME,page),cancelled)
                    return AgentAnswer(actual.detail,true)
                }
                if(calls.isEmpty())return result(turn.text)
                if(round>=MAX_ACTIONS)return result("Stopped at the per-request limit of $MAX_ACTIONS device calls. No further action was run.")
                // Request sequential calls; if a provider returns a batch, fail closed.
                if(calls.size!=1)return result("Stopped: the model proposed simultaneous device calls. No action in that batch was run.")
                val call=calls.single()
                val id=call.optString("call_id")
                if(DeviceTools.completedName(call) in setOf(EpisodeTool.NAME,MovieTool.NAME,YouTubeTool.NAME)){
                    val user=initial.optJSONObject(initial.length()-1)
                    val prompt=user?.opt("content") as? String
                    if(episodeScope==null||round!=0||!validId.matches(id)||prompt==null||user?.optString("role")!="user")
                        return result("Playback needs its own current, permitted request. No playback was started.")
                    onStatus("Checking the requested title…")
                    return EpisodeTool.complete(prompt,episodeScope,turn,call,cancelled,executor)
                }
                if(episodeScope?.clarification!=null)
                    return result("I couldn't match that clarification to a playback action. Nothing was opened.")
                val action=DeviceTools.parse(call)
                if(!validId.matches(id)||!usedIds.add(id)||action==null)
                    return result("Stopped: a device call was invalid or repeated. No action from that call was run.")
                if(stremioAction!=null&&when(action.name){
                    "find_installed_apps" -> InstalledAppSearch.fixedPackage(action.value)==null
                    "launch_installed_app","open_app_settings","force_stop_app" ->
                        action.name!=stremioAction||action.value!=MediaApp.STREMIO_2D_PACKAGE
                    "open_website" -> true
                    else -> false
                })return result("The proposed action did not match your Stremio 2D request. I stopped.")
                onStatus("Local device action: "+action.name)
                val actual=executor.execute(action,cancelled)
                audit.add(actual.audit(action))
                if(cancelled.get())return result("Stopped by you. The actions recorded below have not been undone.")
                // Keep the exact returned items in order, including opaque reasoning state.
                for(i in 0 until turn.output.length())input.put(turn.output.get(i))
                input.put(JSONObject().put("type","function_call_output").put("call_id",id).put("output",actual.json().toString()))
                // A denial, unavailable panel, or failed/unconfirmed result ends the run.
                // Never let the model retry a denied operation or work around it.
                if(!actual.successful)return result("The local action did not complete successfully. No further device actions were attempted.")
            }
        }catch(e:Exception){
            if(audit.isEmpty())throw e
            return result("The model continuation stopped after a device call. Do not automatically retry the actions below.")
        }
        return result("Native agent stopped at its execution limit.")
    }
}
