package dev.quest.assistant

import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.atomic.AtomicBoolean

/** One explicit episode per turn. The model never gets a package, stream, URL or input tool. */
internal object EpisodeTool {
    const val NAME = "play_stremio_episode"
    const val INSTRUCTIONS = "Handle only the user's latest request to play an exact TV episode. " +
        "Use quest.play_stremio_episode once. Strem U2D, stream IO, and similar speech spellings mean Stremio 2D. " +
        "Use only the title, season and episode explicitly requested. Never guess missing details. " +
        "Do not substitute opening the app. After the tool result, return its detail verbatim. Only verified playback counts."
    private val verb = Regex("""^(?:(?:hey )?(?:quest )?assistant )?(?:(?:can|could|would|will) you |i (?:want|would like) to |i d like to |let s )?(?:please )?(?:play|put on|start|watch|show me|start playing|start streaming|stream) """)
    private val forbidden = Regex("""\b(?:not|don t|dont|never|cancel|stop|abort|instead|except|then|or|after that|youtube|netflix|disney|prime video|hulu|plex|browser|trailer|preview|summary|explain|how to|search for)\b""")
    private val compact = Regex("""\bs(\d{1,4})\s*e(\d{1,4})\b""")
    private val season = Regex("""\bseason\s+(\w+)\b""")
    private val episode = Regex("""\bepisode\s+(\w+)\b""")
    private val destination = Regex("""\b(?:on|in|using|with|via|through) (?:the )?str(?:ea|[aeiou])m\s*(?:i\s*o|y\s*o|u\s*o?|me\s*o|io|eo)?(?:\s*(?:2|two)\s*d)?(?: app)?\b""")
    private val otherDestination = Regex("""\b(?:on|in|using|with|via|through) \w""")
    private val callId = Regex("[A-Za-z0-9_.-]{1,64}")

    private val ordinalWords = listOf("first","second","third","fourth","fifth","sixth","seventh","eighth","ninth","tenth")
    private val ordinal = Regex("""\b("""+ordinalWords.joinToString("|")+"""|1st|2nd|3rd|[4-9]th|10th) (season|episode)\b""")
    private val numbered = Regex("""\b(season|episode) number (?=\w)""")
    private fun prompt(text:String):String {
        val words=MediaRules.normalized(text).removeSuffix(" please")
        return ordinal.replace(numbered.replace(words,"$1 ")) { match ->
            val (value,unit)=match.destructured
            val n=value.takeWhile { it.isDigit() }.toIntOrNull() ?: (ordinalWords.indexOf(value)+1)
            "$unit $n"
        }
    }

    fun hasOrdinal(text:String)=ordinal.containsMatchIn(MediaRules.normalized(text))
    fun candidate(text:String):Boolean {
        if(text.length !in 5..300)return false
        val p=prompt(text)
        return verb.containsMatchIn(p) && (compact.containsMatchIn(p) ||
            (season.containsMatchIn(p) && episode.containsMatchIn(p)))
    }

    private fun number(p:String):EpisodeNumber? {
        fun read(match:MatchResult?,index:Int=1) = match?.groupValues?.get(index)?.let(StremioEpisodeRules::number)
        val pair=compact.find(p)
        if(pair!=null){
            if(pair.next()!=null || season.containsMatchIn(p) || episode.containsMatchIn(p))return null
            return EpisodeNumber(read(pair)?:return null,read(pair,2)?:return null)
        }
        val s=season.find(p)?:return null
        val e=episode.find(p)?:return null
        if(s.next()!=null || e.next()!=null)return null
        return EpisodeNumber(read(s)?:return null,read(e)?:return null)
    }

    fun validTitle(title:String) = title.length in 2..120 && title.none { it.isISOControl() } &&
        MediaRules.normalized(title).length>=2 && !MediaRules.unsafe(title) &&
        !title.contains("://") && !title.contains('@')

    fun matches(text:String,title:String,expected:EpisodeNumber):Boolean {
        if(!candidate(text)||!validTitle(title)||MediaRules.unsafe(text))return false
        val p=prompt(text)
        if(forbidden.containsMatchIn(p)||number(p)!=expected)return false
        // Remove only the requested title and recognized syntax. No invented
        // title, conflicting episode, second command or unrelated destination.
        val body=verb.replaceFirst(p,"")
        val words=MediaRules.normalized(title)
        val match=Regex("\\b"+Regex.escape(words)+"\\b").find(body)?:return false
        if(match.next()!=null)return false
        var rest=body.removeRange(match.range)
        for (part in listOf(destination,compact,season,episode)) rest=part.replace(rest," ")
        if(otherDestination.containsMatchIn(rest.trim()))return false
        return rest.trim().split(Regex("\\s+")).all { it in setOf("","of","from","for","the","please","playing","streaming","anime") }
    }

    // Clear title-first requests do not need a model round-trip. Keep app
    // aliases, title ambiguity and unusual ordering on their existing paths.
    private val direct=Regex("""^(?:(?:can|could|would|will) you |i (?:want|would like) to |i d like to |let s )?(?:please )?(?:play|put on|watch|start playing|start) (.+)$""")
    private val namedApp=Regex(""" (?:on|in) stremio(?: (?:2|two) ?d)?$""")
    fun local(text:String):MediaRequest? {
        if(!candidate(text) || text.any(Char::isISOControl))return null
        val p=prompt(text)
        val body=direct.matchEntire(p)?.groupValues?.get(1)?:return null
        val raw=body.replace(namedApp,"")
        if(otherDestination.containsMatchIn(raw))return null
        val (title,selection)=StremioEpisodeRules.parseTitle(raw)
        if(selection !is EpisodeSelection.Exact || !matches(text,title,selection.number))return null
        return MediaRequest(MediaApp.STREMIO,title,true,false,selection,stremio2DOnly=true)
    }

    fun definitions():JSONArray {
        val fields=JSONObject().put("title",JSONObject().put("type","string"))
        for(key in listOf("season","episode"))fields.put(key,JSONObject().put("type","integer"))
        val schema=JSONObject().put("type","object").put("properties",fields)
            .put("required",JSONArray(listOf("title","season","episode"))).put("additionalProperties",false)
        val tool=JSONObject().put("type","function").put("name",NAME).put("strict",true)
            .put("description","Play one exact series episode in Stremio 2D and verify identity and playback.").put("parameters",schema)
        return JSONArray().put(JSONObject().put("type","namespace").put("name",DeviceTools.NAMESPACE)
            .put("description","Requested Stremio playback only.").put("tools",JSONArray().put(tool)))
    }

    fun parse(item:JSONObject,text:String,spoken:Boolean):DeviceAction? {
        if(DeviceTools.completedName(item)!=NAME || !callId.matches(item.optString("call_id")))return null
        val args=DeviceTools.arguments(item)?:return null
        if(args.length()!=3)return null
        val title=args.opt("title") as? String?:return null
        val number=EpisodeNumber(args.opt("season") as? Int?:return null,args.opt("episode") as? Int?:return null)
        if(!matches(text,title,number))return null
        return DeviceAction(NAME,title,number,spoken).takeIf(DeviceTools::valid)
    }

    fun outcome(check:StremioPlaybackCheck, expected:EpisodeNumber, result:MediaOutcome):ActionResult {
        val verified=check.episodeConfirmed && check.playbackObserved && check.episode==expected &&
            result.episode?.episode==expected && result.evidence==MediaEvidence.PLAYER_CONTROL &&
            check.stopAt=="playback-observed"
        return if(verified)ActionResult("observed",result.detail)
        else ActionResult("unverified","I couldn't verify playback of "+expected.label+" in Stremio. Stage: "+check.stopAt+".")
    }

    fun run(text:String,spoken:Boolean,cancelled:AtomicBoolean,executor:NativeExecutor,
            request:(JSONArray,Boolean)->ModelTurn):AgentAnswer {
        fun blocked()=AgentAnswer("I couldn't verify the requested title, season and episode. No playback was started.",false)
        if(cancelled.get())return blocked()
        // Do not send old messages, previous tool results or other app data.
        val input=JSONArray().put(JSONObject().put("role","user").put("content",text))
        val first=request(input,true)
        if(cancelled.get())return blocked()
        var call:JSONObject?=null
        for(i in 0 until first.output.length()){
            val item=first.output.optJSONObject(i)?:return blocked()
            when(item.optString("type")){
                "function_call"->if(call!=null)return blocked() else call=item
                "message","reasoning"->Unit
                else->return blocked()
            }
        }
        val item=call?:return blocked()
        val action=parse(item,text,spoken)?:return blocked()
        if(cancelled.get())return blocked()
        val actual=executor.execute(action,cancelled)
        val local=AgentAnswer(actual.detail,true,false)
        if(cancelled.get() || actual.status !in setOf("observed","unverified","unavailable"))return local
        for(i in 0 until first.output.length())input.put(first.output.get(i))
        input.put(JSONObject().put("type","function_call_output").put("call_id",item.getString("call_id"))
            .put("output",actual.json().toString()))
        // This last turn has no tools. A dropped connection, hallucinated success
        // or second call cannot replace the local evidence or repeat playback.
        return try {
            val answer=request(input,false).text.trim()
            local.copy(text=if(answer==actual.detail)answer else actual.detail,episodeReceipt=true)
        }catch(_:Exception){ local }
    }
}
