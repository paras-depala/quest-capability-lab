package dev.quest.assistant

import org.json.JSONArray
import org.json.JSONObject

/** A movie has one catalogue ID, never an invented season or episode. */
internal object MovieTool {
    const val NAME="play_stremio_movie"
    private val action=Regex("""\b(?:play|watch|put on|show me|stream|start|stick on|throw on|fire up|pop on|put .+ on)\b""")
    private val local=Regex("""^(?:(?:can|could|would|will) you |i (?:want|would like) to |i d like to |let s )?(?:please )?(?:play|put on|watch|start playing|start) (?:the )?(?:film|movie) (.+)$""")
    private val suffix=Regex(""" (?:on|in) (?:stremio|streamio|stromio)(?: (?:2|two) ?d)?$""")
    private val release=Regex("""(?:^| )((?:18|19|20)\d\d)(?= |$)""")
    private val tv=Regex("""\b(?:episodes?|seasons?|series|show called|s\d+ ?e\d+|tv show|next episode)\b""")
    fun validYear(year:Int?)=year==null||year in 1888..java.time.Year.now().value+1

    fun definition():JSONObject {
        val fields=JSONObject().put("title",JSONObject().put("type","string"))
            .put("year",JSONObject().put("type",JSONArray(listOf("integer","null"))))
        val schema=JSONObject().put("type","object").put("properties",fields)
            .put("required",JSONArray(listOf("title","year"))).put("additionalProperties",false)
        return JSONObject().put("type","function").put("name",NAME).put("strict",true)
            .put("description","Play a movie in Stremio 2D. Use the literal film title. Year must be null unless the user specified the release year.")
            .put("parameters",schema)
    }

    fun local(text:String):MediaRequest? {
        val p=MediaRules.normalized(text).removeSuffix(" please").replace(suffix,"")
        val raw=local.matchEntire(p)?.groupValues?.get(1)?:return null
        // A year is a qualifier at the edges. Leave internal digits and
        // year-only titles intact for exact catalogue matching.
        val match=release.findAll(raw).singleOrNull()?.takeIf{it.range.first==0||it.range.last==raw.lastIndex}
        val year=match?.groupValues?.get(1)?.toIntOrNull()?.takeIf{validYear(it)&&raw!=it.toString()}
        val title=if(year==null)raw else raw.removeRange(requireNotNull(match).range).trim()
        if(!matches(text,title,year))return null
        return MediaRequest(MediaApp.STREMIO,title,true,false,EpisodeSelection.Movie(year),stremio2DOnly=true)
    }

    fun matches(text:String,title:String,year:Int?):Boolean {
        if(!validYear(year)||!EpisodeTool.validTitle(title)||MediaRules.unsafe(text)||text.length !in 5..300)return false
        val p=MediaRules.normalized(text)
        if(Regex("""\b(?:youtube|netflix|disney|plex|prime video|hulu|trailer|preview|browser|vlc|kodi|apple tv|chromecast|and then|then play|and play|and watch)\b""").containsMatchIn(p))return false
        if(tv.containsMatchIn(p)||text.any{it.isISOControl()||it in "@;=/"})return false
        val words=MediaRules.normalized(title)
        val span=Regex("\\b"+Regex.escape(words)+"\\b").find(p)?:return false
        if(span.next()!=null)return false
        var rest=p.replaceRange(span.range," title ")
        if(year!=null){
            val y=release.find(rest)?:return false
            if(y.groupValues[1]!=year.toString()||y.next()!=null)return false
            rest=rest.removeRange(y.range)
        }
        rest=rest.replace(Regex("""\s+""")," ").trim()
        return action.containsMatchIn(rest)&&EpisodeTool.safeMovieContext(rest)
    }

    fun outcome(check:StremioPlaybackCheck,result:MediaOutcome):ActionResult {
        val verified=check.movie&&check.movieConfirmed&&check.clockAdvanced&&check.playbackObserved&&
            check.directDispatched&&check.stopAt=="playback-observed"&&result.moviePlaying&&result.episodePlaying
        return if(verified)ActionResult("observed",result.detail)
            else ActionResult("unverified","I couldn't verify movie playback in Stremio. Stage: "+check.stopAt+".")
    }

    fun parse(item:JSONObject,text:String,spoken:Boolean):DeviceAction? {
        if(DeviceTools.completedName(item)!=NAME||!item.optString("call_id").matches(Regex("[A-Za-z0-9_.-]{1,64}")))return null
        val args=DeviceTools.arguments(item)?:return null
        if(args.length()!=2||!args.has("year"))return null
        val title=args.opt("title") as? String?:return null
        val year=if(args.isNull("year"))null else (args.opt("year") as? Int?:return null)
        if(!matches(text,title,year))return null
        return DeviceAction(NAME,title,spoken=spoken,year=year).takeIf(DeviceTools::valid)
    }
}
