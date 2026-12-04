package dev.quest.assistant

import java.net.URLEncoder
import java.nio.charset.StandardCharsets

internal enum class StremioPage(val path: String?) {
    LAUNCHER(null),
    BOARD("/board"),
    DISCOVER("/discover"),
    LIBRARY("/library"),
    SEARCH("/search"),
    TITLE("/detail/series/tt0108778");

    fun uri(query: String? = null): String? {
        val destination = path ?: return null
        if (this != SEARCH) return "stremio://"+destination
        val title = query?.takeIf { it.length in 2..160 && it.isNotBlank() && it.none(Char::isISOControl) }
            ?: return null
        val encoded = URLEncoder.encode(title, StandardCharsets.UTF_8).replace("+", "%20")
        return "stremio://"+destination+"?search="+encoded
    }
}

internal object StremioDiscoveryMetadata {
    const val SAMPLE_TITLE = "Friends"
    private val resourceName = Regex("[A-Za-z][A-Za-z0-9_]{0,63}")
    private val className = Regex("android\\.(?:view|widget|webkit)\\.[A-Za-z][A-Za-z0-9_]{0,63}")
    private val knownLabels = setOf(
        "back", "board", "home", "discover", "library", "search", "search stremio", "filter",
        "movies", "series", "episodes", "season", "next episode", "previous episode",
        "play", "pause", "resume", "subtitles", "audio", "add to library", "remove from library",
        "show more", "see all", "scroll forward", "scroll backward"
    )

    fun resource(packageName: String, raw: String?): String? =
        raw?.takeIf { it.startsWith("$packageName:id/") }
            ?.substringAfter('/')?.takeIf(resourceName::matches)

    fun role(raw: String?): String = raw?.takeIf(className::matches)?.substringAfterLast('.') ?: "Custom"

    fun label(raw: String?): String? =
        raw?.takeIf { it.length <= 48 }?.let(MediaRules::normalized)?.takeIf(knownLabels::contains)
}
