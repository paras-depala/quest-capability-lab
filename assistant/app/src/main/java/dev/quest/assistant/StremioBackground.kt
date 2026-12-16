package dev.quest.assistant

import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.URI
import java.net.URLEncoder
import java.util.Base64
import java.util.zip.Deflater
import java.util.zip.DeflaterOutputStream

/** Configuration paths may contain credentials. Never include them in a report or player intent. */
internal object StremioBackground {
    private val hosts = setOf("torrentio.strem.fun", "thepiratebay-plus.strem.fun")
    private val hash = Regex("[0-9a-fA-F]{40}")
    private val marker = Regex("""(?i)(?<![a-z0-9])s(\d{1,4})[\s._-]*e(\d{1,4})(?!\d)""")

    fun manifest(value: String): String? = runCatching {
        val url = value.trim().replaceFirst(Regex("^stremio://"), "https://")
        val uri = URI(url)
        require(url.length <= 4096 && uri.scheme == "https" && uri.rawAuthority in hosts)
        require(uri.rawQuery == null && uri.rawFragment == null && uri.path.endsWith("/manifest.json"))
        require(uri.rawPath.endsWith("/manifest.json") && uri.path.none { it.isISOControl() || it == '\\' })
        require(uri.path.split('/').none { it == "." || it == ".." })
        url
    }.getOrNull()

    fun installed(result: JSONObject): List<String> {
        val entries = result.getJSONArray("addons")
        require(entries.length() <= 256)
        return (0 until entries.length()).mapNotNull { i ->
            val row = entries.getJSONObject(i)
            val meta = row.optJSONObject("manifest") ?: return@mapNotNull null
            if (!supportsSeries(meta)) return@mapNotNull null
            manifest(row.optString("transportUrl"))
        }.distinct().also { require(it.size in 1..6) }
    }

    private fun supportsSeries(meta: JSONObject): Boolean {
        val resources = meta.optJSONArray("resources") ?: return false
        return (0 until resources.length()).any { j ->
            val type = resources.optJSONObject(j)
            val types = type?.optJSONArray("types") ?: meta.optJSONArray("types")
            (type?.optString("name") ?: resources.optString(j)) == "stream" &&
                types != null && (0 until types.length()).any { types.optString(it) == "series" }
        }
    }

    // Exclude retired endpoints at import. A later failure during ranking still triggers the UI fallback.
    fun reachable(links: List<String>, stopped: () -> Boolean, fetch: (String) -> JSONObject): List<String> {
        val verified = mutableListOf<String>()
        for (url in links) {
            if (stopped()) return emptyList()
            if (manifest(url) != url) continue
            val supported = runCatching { supportsSeries(fetch(url)) }.getOrDefault(false)
            if (supported) verified.add(url)
        }
        return if (stopped()) emptyList() else verified
    }

    // Avoid generated toString leaking stream identifiers.
    class Choice(val uri: String, val rank: StremioEpisodeRules.StreamRank,
                 val comparison: StremioEpisodeRules.StreamComparison, val count: Int, val key:String="")
    class Result(val status: String, val choice: Choice? = null)
    private class Candidate(val payload: JSONObject?, val rank: StremioEpisodeRules.StreamRank, val host: String = "", val bytes:Long?=null)

    fun resolve(links: List<String>, series: String, episode: EpisodeNumber?,
                cancelled: () -> Boolean, fetch: (String) -> JSONObject): Result =
        resolveWithPolicy(links,series,episode,null,cancelled,fetch)

    fun resolveWithPolicy(links: List<String>, series: String, episode: EpisodeNumber?, recovery:StreamRecovery?,
                cancelled: () -> Boolean, fetch: (String) -> JSONObject): Result {
        if (links.isEmpty()) return Result("not-connected")
        if (links.size > 6 || StremioEpisodeRules.detailUri(series, episode) == null) return Result("invalid")
        val type = if (episode == null) "movie" else "series"
        val video = if (episode == null) series else "$series:${episode.season}:${episode.episode}"
        val candidates = linkedMapOf<String, Candidate>()
        try {
            for (link in links.distinct()) {
                if (cancelled()) return Result("cancelled")
                if (manifest(link) != link) return Result("invalid")
                val response = fetch(link.removeSuffix("manifest.json") + "stream/$type/$video.json")
                val streams = response.getJSONArray("streams")
                if (streams.length() > 500) return Result("incomplete")
                for (i in 0 until streams.length()) {
                    if (cancelled()) return Result("cancelled")
                    val stream = streams.getJSONObject(i)
                    val labels = listOf("name", "title", "description").map { stream.optString(it, "") }
                    if (labels.any { it.length > 4096 }) return Result("incomplete")
                    val rank = StremioEpisodeRules.streamRank(labels) ?: continue
                    if (rank.resolution == null) continue
                    val markers = marker.findAll(labels.joinToString("\n")).map {
                        EpisodeNumber(it.groupValues[1].toInt(), it.groupValues[2].toInt())
                    }.toSet()
                    if (markers.any { it != episode }) continue
                    // Forward only the selected content identifier and episode file index.
                    val info = stream.optString("infoHash").lowercase(java.util.Locale.ROOT)
                    val index = stream.opt("fileIdx")
                    if (!hash.matches(info) || stream.has("url") || stream.has("externalUrl") ||
                        stream.has("ytId") || stream.has("nzbUrl") ||
                        (index != null && index != JSONObject.NULL && (index !is Int || index !in 0..100000)) ||
                        (episode != null && index !is Int && markers != setOf(episode))) {
                        // An unsupported leader must prevent a lower-ranked direct launch.
                        candidates["unsupported:" + candidates.size] = Candidate(null, rank)
                        continue
                    }
                    val payload = JSONObject().put("infoHash", info)
                    if (index is Int) payload.put("fileIdx", index)
                    val id = "$info:${index as? Int}"
                    val prior = candidates[id]
                    if (prior != null && prior.rank.resolution != rank.resolution) return Result("inconsistent")
                    if (prior == null || (rank.seeds ?: -1) > (prior.rank.seeds ?: -1))
                        candidates[id] = Candidate(payload, rank, URI(link).host, StreamRecovery.bytes(labels.joinToString(" ")))
                }
            }
            if (cancelled()) return Result("cancelled")
            val all = candidates.values.toList()
            val ids=candidates.keys.toList()
            val normal=StremioEpisodeRules.compareStreams(all.map { it.rank })
            val winner=if(recovery==null)normal.winner ?: return Result(if (all.isEmpty()) "empty" else "ambiguous")
                else {
                    val usable=all.indices.filter{all[it].payload!=null}
                    val selected=recovery.select(usable.map{StreamRecovery.Option(ids[it],all[it].rank,all[it].bytes)})
                        ?:return Result("no-alternative")
                    usable[selected]
                }
            val comparison=if(recovery==null)normal else StremioEpisodeRules.compareStreams(listOf(all[winner].rank))
            val best = all[winner]
            return Result("ranked", Choice(player(best.payload ?: return Result("unsupported"), best.host, series, video), best.rank, comparison, all.size,ids[winner]))
        } catch (_: Exception) {
            return Result(if (cancelled()) "cancelled" else "unavailable")
        }
    }

    private fun player(stream: JSONObject, host: String, series: String, video: String): String {
        require(host in hosts)
        val bytes = ByteArrayOutputStream()
        val deflater = Deflater(Deflater.NO_COMPRESSION)
        try {
            DeflaterOutputStream(bytes, deflater).use { it.write(stream.toString().toByteArray(Charsets.UTF_8)) }
        } finally {
            deflater.end()
        }
        // Stremio's contextual route fetches episode metadata. Keep configured paths off the intent.
        val parts = listOf(Base64.getEncoder().encodeToString(bytes.toByteArray()), "https://$host/manifest.json",
            "https://v3-cinemeta.strem.io/manifest.json", if (series == video) "movie" else "series", series, video)
        return "stremio:///player/" + parts.joinToString("/") { URLEncoder.encode(it, "UTF-8") }
    }
}
