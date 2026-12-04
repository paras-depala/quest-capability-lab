package dev.quest.assistant

internal enum class StremioPage(val path: String?) {
    LAUNCHER(null),
    BOARD("/board"),
    DISCOVER("/discover"),
    LIBRARY("/library"),
    SEARCH("/search?search=Friends"),
    TITLE("/detail/series/tt0108778");

    val uri: String? get() = path?.let { "stremio://"+it }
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
