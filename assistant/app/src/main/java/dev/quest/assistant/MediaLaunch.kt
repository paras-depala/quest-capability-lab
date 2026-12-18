package dev.quest.assistant

import java.util.Locale

/** Only a whole request to open a supported app. Never parse a query or title as a launcher. */
internal data class MediaLaunch(val app: MediaApp, val stremio2DOnly: Boolean = app == MediaApp.STREMIO) {
    fun command() = UiSpeech("open media", app.name, if (app == MediaApp.STREMIO) "2d" else "")

    companion object {
        private val spaces = Regex(" +")
        private val lead = Regex("""^(?:(?:hey |ok |okay )?(?:rosie|(?:quest )?assistant)[,:]? )?(?:please,? )?(?:(?:can|could|would|will) you,? |i(?:'d like| would like| want) to )?(?:please,? |just )?""")
        private val tail = Regex("""(?: for me)?(?: right now| now)?(?:,? please)?$""")
        private val launch = Regex("""(?:open(?: up)?|launch|start(?: up)?|load(?: up)?|bring up|pull up|bring back|(?:go|switch|take me|get me) (?:back )?to|return to) (.+)""")
        private val separated = Regex("""(?:bring|pull|open|load|start) (.+) up""")
        private val name = Regex("""(?:the |my )?(.+?)(?: app| application)?""")
        private val twoD = Regex("""[ -]?(?:2|two)[ -]?d$""")
        private val stremio = Regex("""(?:strem|stream|strom) ?(?:i ?o|y ?o|e ?o|me o)""")

        // Other installed apps still require same-turn discovery and a unique
        // launcher. The model can search only for the name in the request.
        fun requestedName(text: String): String? {
            if (text.length !in 5..160 || text.any(Char::isISOControl)) return null
            // Retain quotes, URL punctuation and extra words so they cannot
            // disappear during normalization and leave a valid command.
            val words = text.trim().lowercase(Locale.ROOT).replace('’', '\'')
                .replace(spaces, " ").trimEnd('.', '!', '?').replaceFirst(lead, "").replace(tail, "")
            val request = separated.matchEntire(words) ?: launch.matchEntire(words) ?: return null
            return name.matchEntire(request.groupValues[1])?.groupValues?.get(1)
        }

        fun parse(text: String): MediaLaunch? {
            val target = requestedName(text) ?: return null
            when (target) {
                "youtube", "you tube" -> return MediaLaunch(MediaApp.YOUTUBE)
                "netflix", "net flix" -> return MediaLaunch(MediaApp.NETFLIX)
            }
            val base = target.replace(twoD, "")
            val explicit2D = base != target
            if (stremio.matches(base) || explicit2D && base in setOf("strem u", "stream u", "stremu", "streamu"))
                return MediaLaunch(MediaApp.STREMIO)
            return null
        }
    }
}
