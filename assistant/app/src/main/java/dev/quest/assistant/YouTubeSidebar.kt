package dev.quest.assistant

import java.util.Locale

internal sealed interface YouTubeListRequest : PlayerWindowRequest

internal data object YouTubeSkipAd : YouTubeListRequest

internal sealed interface YouTubeSidebar : YouTubeListRequest {
    data object Close : YouTubeSidebar
    data class Play(val index: Int) : YouTubeSidebar
    data class Scroll(val down: Boolean) : YouTubeSidebar
}

internal data class PlayerAppClose(val app: MediaApp) : PlayerWindowRequest

/** Only a complete, explicit request. Never close an app from a query, title or sidebar command. */
internal sealed interface PlayerWindowRequest {
    companion object {
        private val spaces = Regex(" +")
        private val lead = Regex("""^(?:(?:hey |ok |okay )?(?:rosie|(?:quest )?assistant)[,:]? )?(?:please,? )?(?:(?:can|could|would|will) you,? |i(?:'d like| would like| want) to )?(?:please,? |just )?""")
        private val tail = Regex("""(?: for me)?(?: right now| now)?(?:,? please)?$""")
        private const val yt = "you ?tube(?: vr)?"
        private const val panel = "(?:the )?(?:$yt(?:'s)? )?side ?bar(?: (?:in|on|of) (?:the )?$yt(?: app)?)?"
        private val closePanel = Regex("(?:close|hide|dismiss|collapse) $panel")
        private val scroll = Regex("scroll (?:(up|down) (?:(?:in|on|through) )?$panel|$panel (up|down))")
        private val play = Regex("(?:play|select|open) (?:the )?(?:(video|links?) )?(?:number )?([a-z0-9]+)(?: (video|links?|one))? (?:in|on|from) $panel")
        private val skipAd = Regex("(?:(?:(?:on|in) )?(?:the )?$yt(?: app)?[,:]? )?skip (?:the |this )?(?:$yt(?:'s)? )?(?:ad|advert|advertisement)s?(?: (?:on|in) (?:the )?$yt(?: app)?)?")
        private val closeApp = Regex("(?:close(?: down| out of)?|shut down|quit|exit|dismiss) (.+)")
        private val ordinal = "first second third fourth fifth sixth seventh eighth ninth tenth eleventh twelfth thirteenth fourteenth fifteenth sixteenth seventeenth eighteenth nineteenth twentieth".split(' ')
        private val cardinal = "one two three four five six seven eight nine ten eleven twelve thirteen fourteen fifteen sixteen seventeen eighteen nineteen twenty".split(' ')
        private val number = Regex("([1-9][0-9]{0,2})(st|nd|rd|th)?")

        fun index(word: String): Int? {
            ordinal.indexOf(word).takeIf { it >= 0 }?.let { return it + 1 }
            cardinal.indexOf(word).takeIf { it >= 0 }?.let { return it + 1 }
            val match = number.matchEntire(word) ?: return null
            val n = match.groupValues[1].toInt()
            val suffix = if (n % 100 in 11..13) "th" else when (n % 10) {
                1 -> "st"
                2 -> "nd"
                3 -> "rd"
                else -> "th"
            }
            return n.takeIf { match.groupValues[2].isEmpty() || match.groupValues[2] == suffix }
        }

        // Short selections and scrolls belong to the exact player bound to this turn.
        fun youtube(target: PlaybackTarget?) = target?.app == MediaApp.YOUTUBE &&
            target.packageName == "com.google.android.apps.youtube.vr.oculus"

        fun focused(text: String, target: PlaybackTarget?): YouTubeBrowse? =
            if (youtube(target)) YouTubeBrowse.parse(text, focused = true) else null

        fun listChoice(text: String, target: PlaybackTarget?): YouTubeBrowse? =
            if (target == null) YouTubeBrowse.standalone(text) else focused(text, target)

        fun normalize(text: String): String = text.trim().lowercase(Locale.ROOT).replace('’', '\'').replace(spaces, " ")
                .trimEnd('.', '!', '?').replaceFirst(lead, "").replace(tail, "")

        fun parse(text: String): PlayerWindowRequest? {
            if (text.length !in 5..160 || text.any(Char::isISOControl)) return null
            val request = normalize(text)
            if (skipAd.matches(request)) return YouTubeSkipAd
            val words = request.replace(Regex("^in (?:the )?$yt(?: app)?,? "), "")
            if (closePanel.matches(words)) return YouTubeSidebar.Close
            scroll.matchEntire(words)?.let { return YouTubeSidebar.Scroll("down" in it.groupValues) }
            play.matchEntire(words)?.destructured?.let { (before, word, after) ->
                if (before.isNotEmpty() && after.isNotEmpty()) return null
                return index(word)?.let(YouTubeSidebar::Play)
            }
            YouTubeBrowse.parse(text)?.let { return it }
            val name = closeApp.matchEntire(request)?.groupValues?.get(1) ?: return null
            val target = name.removeSuffix(" window").replace(Regex("^((?:the )?you ?tube) vr(?= app$|$)"), "$1")
            if (target.endsWith(" up")) return null
            val app = MediaLaunch.parse("open $target")?.app ?: return null
            return if (app == MediaApp.YOUTUBE || app == MediaApp.STREMIO) PlayerAppClose(app) else null
        }
    }
}
