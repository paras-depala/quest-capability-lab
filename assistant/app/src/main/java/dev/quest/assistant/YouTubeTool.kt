package dev.quest.assistant

import org.json.JSONArray
import org.json.JSONObject

/** The model supplies search terms and an optional creator, never a link or a UI action. */
internal object YouTubeTool {
    const val NAME="play_youtube_video"
    const val INSTRUCTIONS="For a clear immediate YouTube video request, use quest.play_youtube_video once as your FIRST action. "+
        "It searches and plays in the native YouTube app. Never substitute links, a browser, app lookup or a launcher. "+
        "Use the user's literal subject or title, leave the creator out of query and supply creator separately when named. "+
        "Use exactTitle only for a specified exact title. Keep distinguishing words and numbers. "+
        "If a specific video is intended but unclear, ask one short question. Do not call for information, searches alone, "+
        "a mention, cancellation, other destinations, future or compound tasks. Only report the actual returned result. "
    const val FOLLOW_UP="The last user message answers your immediately preceding playback clarification. "+
        "Preserve the original play intent and destination, combine the user's details across those two turns, "+
        "and use the appropriate playback tool now if specific enough. A confirmed creator from your question counts. "+
        "Do not invent titles, creators, years or episode numbers. A change of subject or a refusal cancels the request. "

    fun definition():JSONObject {
        val fields=JSONObject().put("query",JSONObject().put("type","string"))
            .put("creator",JSONObject().put("type",JSONArray(listOf("string","null"))))
            .put("exactTitle",JSONObject().put("type","boolean"))
        val schema=JSONObject().put("type","object").put("properties",fields)
            .put("required",JSONArray(listOf("query","creator","exactTitle"))).put("additionalProperties",false)
        return JSONObject().put("type","function").put("name",NAME).put("strict",true)
            .put("description","Play a requested YouTube video and check the native player. Query is the title or topic without creator. Creator is null unless requested or confirmed.")
            .put("parameters",schema)
    }

    private val fillers=("a an the on in to of from for with by about like you my me please this that i want wanna "+
        "can could will would mind kindly now just put watch play playing show start stream get see find video videos youtube "+
        "you tube vr it yes yeah yep okay ok ah mean s d let us assistant hey quest called titled channel rosie we putting watching feel ahead going").split(" ").toSet()
    private val youtube=Regex("""\b(?:you ?tube|videos?)\b""")
    private val wrong=Regex("""\b(?:stremio|streamio|stromio|vimeo|twitch|tiktok|plex|airplay|chromecast|netflix|disney|apple tv|tv app|other app|open website|playlist)\b""")
    private fun norm(s:String)=MediaRules.normalized(s).replace(Regex("""\bspeed run\b"""),"speedrun")
    private fun terms(s:String)=norm(s).split(" ").filter{it.isNotBlank()&&it !in fillers}.toSet()

    fun valid(query:String,creator:String?)=EpisodeTool.validTitle(query)&&query==query.trim()&&
        (creator==null||creator.length<=60&&EpisodeTool.validTitle(creator)&&creator==creator.trim())&&
        query.length+(creator?.length?:0)<160&&listOfNotNull(query,creator).all{value->
            value.none{it in "/;=<>:"}&&!wrong.containsMatchIn(norm(value))&&!value.contains("www.",true)
        }

    fun parse(item:JSONObject,text:String,scope:EpisodeTool.Scope):DeviceAction? {
        if(DeviceTools.completedName(item)!=NAME||!item.optString("call_id").matches(Regex("[A-Za-z0-9_.-]{1,64}")))return null
        val args=DeviceTools.arguments(item)?:return null
        if(args.length()!=3||!args.has("creator"))return null
        val query=args.opt("query") as? String?:return null
        val proposed=if(args.isNull("creator"))null else (args.opt("creator") as? String?:return null)
        val exact=args.opt("exactTitle") as? Boolean?:return null
        val prior=scope.clarification
        val combined=prior?.combined(text)?:text
        if(!PlaybackClarification.playback(prior?.original?:text)||!PlaybackClarification.safe(text)||
            wrong.containsMatchIn(norm(combined)))return null
        val confirmed=prior?.confirmedCreator(text)
        val creator=proposed?:confirmed
        if(!valid(query,creator)||!youtube.containsMatchIn(norm(combined))&&confirmed==null)return null
        if(confirmed!=null&&norm(creator.orEmpty())!=norm(confirmed))return null
        if(creator!=null&&confirmed==null&&" "+norm(creator)+" " !in " "+norm(combined)+" ")return null
        val asked=terms(combined)
        val offered=terms(query)+terms(creator.orEmpty())
        if((terms(query)-terms(creator.orEmpty())).isEmpty()||!offered.containsAll(asked)||!(asked+terms(confirmed.orEmpty())).containsAll(offered))return null
        if(prior!=null&&terms(text).isEmpty()&&confirmed==null)return null
        if(prior!=null&&terms(prior.original).isNotEmpty()&&terms(text).intersect(offered).isEmpty()&&confirmed==null)return null
        val quoted=Regex("\"([^\"]+)\"").find(combined)?.groupValues?.get(1)
        if(quoted!=null&&norm(query)!=norm(quoted))return null
        return DeviceAction(NAME,query,spoken=scope.spoken,creator=creator,exactTitle=exact||quoted!=null)
            .takeIf(DeviceTools::valid)
    }

    fun request(action:DeviceAction):MediaRequest {
        val query=if(action.creator==null||norm(action.value).contains(norm(action.creator)))action.value
            else action.creator+" "+action.value
        return MediaRequest(MediaApp.YOUTUBE,query,true,!action.exactTitle,
            youtube=Target(action.value,action.creator,action.exactTitle))
    }
    data class Target(val title:String,val creator:String?,val exact:Boolean){
        fun matches(candidate:String,channel:String?):Boolean {
            if(MediaRules.unsafe(candidate)||channel?.let{MediaRules.unsafe(it)}==true)return false
            if(creator!=null){
                val owner=norm(channel?:return false).replace(" ","")
                val name=norm(creator).replace(" ","")
                if(owner!=name&&owner!=name+"tv")return false
            }
            if(exact)return norm(candidate)==norm(title)
            val needed=terms(title)-terms(creator.orEmpty())
            return needed.isNotEmpty()&&terms(candidate).containsAll(needed)
        }
    }

    fun outcome(result:MediaOutcome):ActionResult {
        val player=result.player
        val observed=result.searchObserved&&result.evidence==MediaEvidence.PLAYER_CONTROL&&
            player?.app==MediaApp.YOUTUBE&&player.packageName in MediaApp.YOUTUBE.packages
        return if(observed)ActionResult("observed","YouTube opened the matching video and showed its title and Pause control.")
            else ActionResult("unverified","I couldn't verify YouTube playback. "+result.detail)
    }
}
