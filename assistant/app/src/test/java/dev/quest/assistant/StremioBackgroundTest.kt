package dev.quest.assistant

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.net.URLDecoder
import java.util.Base64
import java.util.zip.InflaterInputStream

class StremioBackgroundTest {
    private val link = "https://torrentio.strem.fun/fixture%7Csort/manifest.json"
    private val second = "https://thepiratebay-plus.strem.fun/manifest.json"
    private val ep = EpisodeNumber(2, 1)
    private fun stream(id: Char, name: String, seeds: Int) = JSONObject().put("name", name)
        .put("description", "S02E01\n👤 $seeds").put("infoHash", id.toString().repeat(40)).put("fileIdx", 3)
    private fun response(vararg rows: JSONObject) = JSONObject().put("streams", JSONArray(rows.toList()))
    private fun resolve(vararg rows: JSONObject) =
        StremioBackground.resolve(listOf(link), "tt1234567", ep, { false }) { response(*rows) }

    @Test fun acceptsOnlyInstalledSeriesProvidersAndPreservesTheirConfiguration() {
        val meta = JSONObject().put("resources", JSONArray().put(JSONObject().put("name", "stream")
            .put("types", JSONArray().put("series"))))
        fun entry(url: String) = JSONObject().put("transportUrl", url).put("manifest", meta)
        val collection = JSONObject().put("addons", JSONArray().put(entry(link)).put(entry(link))
            .put(entry("https://localhost/manifest.json")).put(entry(second).put("manifest", JSONObject())))
        assertEquals(listOf(link), StremioBackground.installed(collection))
        assertEquals(link, StremioBackground.manifest(link.replace("https:", "stremio:")))
        listOf("http://torrentio.strem.fun/manifest.json", "https://torrentio.strem.fun@localhost/manifest.json",
            "https://torrentio.strem.fun.evil.invalid/manifest.json", "$link?url=evil", "$link#secret",
            "https://torrentio.strem.fun/%2e%2e/manifest.json").forEach { assertNull(StremioBackground.manifest(it)) }
    }

    @Test fun retiredHostsAreSkippedOnlyDuringSetupAndCancellationDiscardsTheWholeImport() {
        val meta = JSONObject().put("types",JSONArray().put("series")).put("resources",JSONArray().put("stream"))
        val urls = listOf(second,link)
        assertEquals(listOf(link),StremioBackground.reachable(urls,{false}) {
            if (it == second) error("unreachable")
            meta
        })
        var stopped = false
        assertTrue(StremioBackground.reachable(urls,{stopped}) { stopped=true; meta }.isEmpty())
        assertTrue(StremioBackground.reachable(urls,{false}) { JSONObject() }.isEmpty())
    }

    @Test fun exactSeriesRequestRanksAcrossProvidersAndPlayerOnlyGetsTheChosenFile() {
        val requests = mutableListOf<String>()
        val result = StremioBackground.resolve(listOf(link, second), "tt1234567", ep, { false }) {
            requests.add(it)
            if (it.startsWith("https://torrentio.")) response(stream('a',"1080p",900),stream('b',"2160p",4))
            else response(stream('c',"4K",12).put("sources", JSONArray().put("private")).put("headers","private"))
        }
        assertEquals(listOf(link, second).map { it.removeSuffix("manifest.json") + "stream/series/tt1234567:2:1.json" }, requests)
        val choice = requireNotNull(result.choice)
        assertEquals(3, choice.count)
        assertEquals(StremioEpisodeRules.StreamRank(12,2160), choice.rank)
        assertTrue(choice.uri.startsWith("stremio:///player/"))
        val parts = choice.uri.removePrefix("stremio:///player/").split("/").map { URLDecoder.decode(it,"UTF-8") }
        assertEquals(listOf(second,"https://v3-cinemeta.strem.io/manifest.json","series","tt1234567","tt1234567:2:1"),parts.drop(1))
        val encoded = parts.first()
        val payload = JSONObject(InflaterInputStream(ByteArrayInputStream(Base64.getDecoder().decode(encoded)))
            .bufferedReader().use { it.readText() })
        assertEquals(2, payload.length())
        assertEquals(3, payload.getInt("fileIdx"))
        assertEquals("c".repeat(40), payload.getString("infoHash"))
        assertFalse(choice.toString().contains("player/"))
    }

    @Test fun noGuessingOrForwardingUntrustedActions() {
        val a = stream('a',"2160p",5)
        assertNull(resolve(a,stream('b',"4K",5)).choice)
        assertEquals(1, resolve(a,a).choice?.count)
        assertNull(resolve(a,stream('a',"720p",5)).choice)
        assertNull(resolve(stream('a',"4K",5).put("description","S02E02")).choice)
        assertNull(resolve(stream('a',"4K",5).put("fileIdx",-1)).choice)
        assertNull(resolve(stream('a',"4K",5).put("title","Buy subscription")).choice)
        assertNull(resolve(stream('a',"2160p",5).put("url","https://example.invalid"),stream('b',"1080p",22)).choice)
        assertNull(resolve(JSONObject().put("name","4K").put("infoHash","a".repeat(40))).choice)
        assertNull(resolve(JSONObject().put("name","720p").put("externalUrl","https://example.invalid")).choice)
    }

    @Test fun cancellationFailedProviderAndInvalidEpisodeNeverDispatchPartialWinner() {
        var cancelled = false
        var count = 0
        fun run(id: String) = StremioBackground.resolve(listOf(link,second),id,ep,{cancelled}) {
            count++
            cancelled = true
            response(stream('b',"4K",3))
        }
        assertNull(run("../").choice)
        assertEquals(0,count)
        assertNull(run("tt1234567").choice)
        assertEquals(1,count)
        assertNull(run("tt1234567").choice)
        assertEquals(1,count)
        val result = StremioBackground.resolve(listOf(link,second),"tt1234567",ep,{false}) {
            if (it.startsWith("https://thepiratebay-")) error("private")
            response(stream('b',"4K",3))
        }
        assertEquals("unavailable",result.status)
        assertNull(result.choice)
    }
}
