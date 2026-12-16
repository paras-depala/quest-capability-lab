package dev.quest.assistant

import org.json.JSONArray
import org.json.JSONObject
import java.net.URL
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.time.Instant
import javax.net.ssl.HttpsURLConnection

/** Public Cinemeta series metadata. It carries no Stremio credentials or viewing history. */
internal object StremioCatalog {
    sealed interface Match {
        data class Found(val series: StremioSeries) : Match
        data object Missing : Match
        data object Ambiguous : Match
        data object Unavailable : Match
    }

    fun movie(title:String,year:Int?,cancelled:()->Boolean,expectedId:String?=null,menu:(MovieMenu)->Unit={}):Match {
        if(!EpisodeTool.validTitle(title)||!MovieTool.validYear(year))return Match.Missing
        if(cancelled())return Match.Unavailable
        val query=URLEncoder.encode(title,StandardCharsets.UTF_8).replace("+","%20")
        return try {
            val rows=fetch("/catalog/movie/top/search=$query.json").getJSONArray("metas")
            val candidates=if(expectedId==null)rows else JSONArray().also{subset->
                if(rows.length()<=500)for(i in 0 until rows.length()){
                    val row=rows.optJSONObject(i)?:continue
                    if(row.optString("id")==expectedId)subset.put(row)
                }
            }
            val result=resolveMovie(title,year,candidates,cancelled){id->fetch("/meta/movie/$id.json")}
            if(result==Match.Ambiguous&&!cancelled()){
                val options=mutableListOf<MovieMenu.Version>()
                val seen=mutableSetOf<String>()
                for(i in 0 until rows.length()){
                    if(cancelled())return Match.Unavailable
                    if(options.size>=3||seen.size>=5)break
                    val row=rows.optJSONObject(i)?:continue
                    val id=row.optString("id")
                    if(!StremioEpisodeRules.validId(id)||row.optString("type")!="movie"||
                        MediaRules.normalized(row.optString("name"))!=MediaRules.normalized(title)||!seen.add(id))continue
                    val meta=runCatching{fetch("/meta/movie/$id.json").getJSONObject("meta")}.getOrNull()?:continue
                    val match=resolveMovie(title,year,JSONArray().put(row),cancelled){JSONObject().put("meta",meta)}
                    val released=(match as? Match.Found)?.series?.movieYear?:continue
                    fun person(field:String)=meta.optJSONArray(field)?.optString(0)?.replace("&apos;","'")?.trim()
                        ?.takeIf{it.matches(Regex("""[\p{L}][\p{L} .'\-]{1,42}"""))}
                    options.add(MovieMenu.Version(id,released,person("director"),person("cast")))
                }
                if(options.isNotEmpty())menu(MovieMenu(title,options))
            }
            result
        }catch(_:Exception){Match.Unavailable}
    }

    internal fun resolveMovie(title:String,year:Int?,rows:JSONArray,cancelled:()->Boolean,
                              fetchMeta:(String)->JSONObject):Match {
        if(rows.length()>500||cancelled())return Match.Unavailable
        fun exact(row:JSONObject)=row.optString("type")=="movie" &&
            MediaRules.normalized(row.optString("name"))==MediaRules.normalized(title)
        fun release(row:JSONObject)=row.optString("releaseInfo").toIntOrNull()?:row.optString("year").toIntOrNull()
        val ids=(0 until rows.length()).mapNotNull{i->
            val row=rows.optJSONObject(i)?:return@mapNotNull null
            row.optString("id").takeIf{StremioEpisodeRules.validId(it)&&exact(row)&&(year==null||release(row)==year)}
        }.distinct()
        val id=ids.singleOrNull()?:return if(ids.isEmpty())Match.Missing else Match.Ambiguous
        if(cancelled())return Match.Unavailable
        val row=fetchMeta(id).optJSONObject("meta")?:return Match.Unavailable
        if(row.optString("id")!=id||!exact(row))return Match.Unavailable
        val released=release(row)?:return Match.Unavailable
        if(year!=null&&year!=released)return Match.Unavailable
        val date=runCatching{Instant.parse(row.optString("released"))}.getOrNull()
        if(released>java.time.Year.now().value||date!=null&&date>Instant.now())return Match.Missing
        return Match.Found(StremioSeries(id,row.getString("name"),emptyList(),released))
    }

    fun find(title: String, episode: EpisodeNumber?, cancelled: () -> Boolean): Match {
        if (title.length !in 2..160 || title.any(Char::isISOControl)) return Match.Missing
        val query = URLEncoder.encode(title, StandardCharsets.UTF_8).replace("+", "%20")
        return try {
            val results = fetch("/catalog/series/top/search=$query.json").getJSONArray("metas")
            val ids = (0 until minOf(results.length(), 100)).mapNotNull { index ->
                val row = results.optJSONObject(index) ?: return@mapNotNull null
                row.optString("id").takeIf { StremioEpisodeRules.validId(it) && row.optString("type") == "series" &&
                    MediaRules.normalized(row.optString("name")) == MediaRules.normalized(title) }
            }.distinct()
            resolve(title, ids, episode, cancelled) { id -> fetch("/meta/series/$id.json") }
        } catch (_: Exception) {
            Match.Unavailable
        }
    }

    fun spokenSeries(title:String,episode:EpisodeNumber?,cancelled:()->Boolean):Match = try {
        resolveSpoken(title,episode,cancelled,{fragment->
            val query=URLEncoder.encode(fragment,StandardCharsets.UTF_8).replace("+","%20")
            fetch("/catalog/series/top/search=$query.json").getJSONArray("metas")
        }){id->fetch("/meta/series/$id.json")}
    }catch(_:Exception){Match.Unavailable}

    internal fun resolveSpoken(title:String,episode:EpisodeNumber?,cancelled:()->Boolean,
                               search:(String)->JSONArray,metadata:(String)->JSONObject):Match {
        val rows=mutableListOf<SpokenSeries.Candidate>()
        for(fragment in SpokenSeries.searches(title)){
            if(cancelled())return Match.Unavailable
            rows.addAll(SpokenSeries.candidates(search(fragment)))
        }
        if(cancelled())return Match.Unavailable
        val pick=SpokenSeries.choose(title,rows)
        if(pick.ambiguous)return Match.Ambiguous
        val best=pick.winner?:return Match.Missing
        // A fragment query can omit remakes. Require a fresh full-title lookup
        // to agree on one identity before fetching its verified episode list.
        if(cancelled())return Match.Unavailable
        val full=SpokenSeries.candidates(search(best.name))
        val ids=full.filter{MediaRules.normalized(it.name)==MediaRules.normalized(best.name)}.map{it.id}.distinct()
        if(ids.size>1)return Match.Ambiguous
        if(ids.singleOrNull()!=best.id||cancelled())return Match.Unavailable
        val checked=SpokenSeries.choose(title,rows+full)
        if(checked.winner!=best)return Match.Ambiguous
        val match=resolve(best.name,ids,episode,cancelled,metadata)
        return if(cancelled())Match.Unavailable else match
    }

    internal fun resolve(title: String, ids: List<String>, episode: EpisodeNumber?,
                         cancelled: () -> Boolean, metadata: (String) -> JSONObject): Match {
        if (ids.isEmpty()) return Match.Missing
        if (ids.size > 8 || (ids.size > 1 && episode == null)) return Match.Ambiguous
        val now = Instant.now()
        var match: StremioSeries? = null
        for (id in ids) {
            if (cancelled()) return Match.Unavailable
            val response = metadata(id)
            // Cinemeta returns HTTP 200 with {} for search entries without a series record.
            if (response.length() == 0) continue
            val meta = response.optJSONObject("meta") ?: return Match.Unavailable
            val series = parse(id, meta, now) ?: return Match.Unavailable
            if (MediaRules.normalized(series.title) != MediaRules.normalized(title)) return Match.Unavailable
            if (ids.size > 1 && series.episodes.none { it.number == episode }) continue
            if (match != null) return Match.Ambiguous
            match = series
        }
        return match?.let { Match.Found(it) } ?: if (ids.size > 1) Match.Ambiguous else Match.Unavailable
    }

    fun get(id: String): StremioSeries? {
        if (!StremioEpisodeRules.validId(id)) return null
        return runCatching { parse(id, fetch("/meta/series/$id.json").getJSONObject("meta"), Instant.now()) }.getOrNull()
    }

    fun parse(seriesId: String, meta: JSONObject, now: Instant): StremioSeries? {
        if (meta.optString("id") != seriesId || meta.optString("type") != "series") return null
        val title = meta.optString("name").trim().takeIf { it.length in 2..160 && it.none(Char::isISOControl) } ?: return null
        val videos = meta.getJSONArray("videos")
        val episodes = (0 until minOf(videos.length(), 5000)).mapNotNull { index ->
            val video = videos.optJSONObject(index) ?: return@mapNotNull null
            val season = video.optInt("season")
            val episode = video.optInt("episode")
            if (season !in 1..9999 || episode !in 1..9999 || video.optString("id") != "$seriesId:$season:$episode")
                return@mapNotNull null
            val released = runCatching { Instant.parse(video.optString("released")) }.getOrNull()
            if (released != null && released > now) return@mapNotNull null
            val name = video.optString("title", "").ifBlank { video.optString("name", "") }
                .take(200).replace(Regex("[\\p{Cntrl}]"), " ").trim()
            StremioEpisode(EpisodeNumber(season, episode), name)
        }.distinct().sortedBy { it.number }
        if (episodes.isEmpty() || episodes.map { it.number }.distinct().size != episodes.size) return null
        return StremioSeries(seriesId, title, episodes)
    }

    private const val CATALOGUE = "https://v3-cinemeta.strem.io"
    private const val LIVE = "https://cinemeta-live.strem.io"

    internal fun liveMetadataRedirect(path: String, location: String?): Boolean =
        path.matches(Regex("""/meta/(?:series|movie)/tt[0-9]{6,12}\.json""")) && location == LIVE + path

    private fun fetch(path: String, origin: String = CATALOGUE): JSONObject {
        val connection = URL(origin + path).openConnection() as HttpsURLConnection
        return try {
            connection.instanceFollowRedirects = false
            connection.connectTimeout = 5_000
            connection.readTimeout = 6_000
            connection.setRequestProperty("Accept", "application/json")
            val status = connection.responseCode
            if (status == 307 && origin == CATALOGUE &&
                liveMetadataRedirect(path, connection.getHeaderField("Location"))) {
                return fetch(path, LIVE)
            }
            check(status == 200)
            val content = connection.inputStream.use { input ->
                input.readNBytes(1_500_001).also { check(it.size <= 1_500_000) }
            }
            JSONObject(String(content, StandardCharsets.UTF_8))
        } finally {
            connection.disconnect()
        }
    }
}
