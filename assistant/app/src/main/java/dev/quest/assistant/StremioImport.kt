package dev.quest.assistant

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.net.URL
import java.util.concurrent.atomic.AtomicBoolean
import javax.net.ssl.HttpsURLConnection

internal object StremioImport {
    private const val LINK = "https://link.stremio.com/api/v2/"
    private const val COLLECTION = "https://api.strem.io/api/addonCollectionGet"
    private fun store(context: Context) = ProtectedStore(context, "quest.stremio.providers", "stremio_providers")
    @Volatile var revision = 0L
        private set

    @Synchronized fun save(context: Context, urls: List<String>) {
        require(urls.size <= 6 && urls.all { StremioBackground.manifest(it) == it })
        store(context).write(JSONObject().put("providers", JSONArray(urls.distinct())))
        revision++
    }

    @Synchronized fun read(context: Context): List<String> {
        val array = store(context).read().optJSONArray("providers") ?: return emptyList()
        require(array.length() <= 6)
        return (0 until array.length()).map { requireNotNull(StremioBackground.manifest(array.getString(it))) }
    }

    fun lookup(context: Context, series: String, episode: EpisodeNumber?, recovery:StreamRecovery?=null, stop: () -> Boolean): StremioBackground.Result {
        val deadline = System.nanoTime() + 18_000_000_000L
        val cancelled = { stop() || System.nanoTime() >= deadline }
        return try {
            StremioBackground.resolveWithPolicy(read(context), series, episode, recovery, cancelled) { request(it, cancelled) }
        } catch (_: Exception) {
            StremioBackground.Result("unavailable")
        }
    }

    /** Use Stremio's own link approval. Only the provider snapshot survives this call. */
    class ImportResult(val links: List<String>, val skipped: Int)

    fun link(cancel: AtomicBoolean, show: (String) -> Unit): ImportResult {
        val deadline = System.nanoTime() + 240_000_000_000L
        val stopped = { cancel.get() || System.nanoTime() >= deadline }
        val code = request(LINK + "create?type=Create", stopped).getJSONObject("result").getString("code")
        require(code.matches(Regex("[A-Za-z0-9]{4,12}")))
        if (!stopped()) show(code)
        while (!stopped()) {
            Thread.sleep(3000)
            val reply = request(LINK + "read?type=Read&code=$code", stopped)
            val result = reply.optJSONObject("result")
            if (result == null && reply.optJSONObject("error")?.optInt("code") == 101) continue
            val auth = requireNotNull(result).getString("authKey")
            require(auth.isNotBlank() && auth.length <= 4096)
            val collection = request(COLLECTION, stopped, JSONObject().put("authKey", auth).put("update", false))
            check(!stopped())
            val installed = StremioBackground.installed(collection.getJSONObject("result"))
            val reachable = StremioBackground.reachable(installed, stopped) { request(it, stopped) }
            check(reachable.isNotEmpty() && !stopped())
            return ImportResult(reachable, installed.size - reachable.size)
        }
        error("Link expired")
    }

    private fun request(url: String, stopped: () -> Boolean, body: JSONObject? = null): JSONObject {
        check(!stopped())
        val c = URL(url).openConnection() as HttpsURLConnection
        try {
            c.instanceFollowRedirects = false
            c.useCaches = false
            c.connectTimeout = 4500
            c.readTimeout = 6500
            c.setRequestProperty("Accept", "application/json")
            c.setRequestProperty("User-Agent", "QuestAssistant/0.12.25")
            c.setRequestProperty("Cache-Control", "no-store")
            if (body != null) {
                require(url == COLLECTION)
                c.requestMethod = "POST"
                c.doOutput = true
                c.setRequestProperty("Content-Type", "application/json")
                check(!stopped())
                c.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            }
            check(!stopped() && c.responseCode == 200)
            val bytes = c.inputStream.use { input ->
                val out = java.io.ByteArrayOutputStream()
                val buffer = ByteArray(8192)
                while (true) {
                    check(!stopped())
                    val n = input.read(buffer)
                    if (n < 0) break
                    check(out.size() + n <= 2_000_000)
                    out.write(buffer, 0, n)
                }
                out.toByteArray()
            }
            check(!stopped())
            return JSONObject(String(bytes, Charsets.UTF_8))
        } finally {
            c.disconnect()
        }
    }
}
