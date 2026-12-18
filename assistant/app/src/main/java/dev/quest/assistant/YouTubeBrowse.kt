package dev.quest.assistant

/** A one-based choice in a visible YouTube list. This never launches an app
 * or supplies a search term. Resolve a specific YouTube window before acting. */
internal sealed interface YouTubeBrowse : YouTubeListRequest {
    enum class Surface { VISIBLE, HOME, RESULTS }
    val surface: Surface
    data class Play(val index: Int, override val surface: Surface = Surface.VISIBLE) : YouTubeBrowse
    data class Scroll(val down: Boolean, override val surface: Surface = Surface.VISIBLE) : YouTubeBrowse

    fun inSidebar():YouTubeSidebar? = if(surface!=Surface.VISIBLE)null else when(this){
        is Play->YouTubeSidebar.Play(index)
        is Scroll->YouTubeSidebar.Scroll(down)
    }
    sealed interface Choice {
        data class Ready(val node:Int,val title:String?=null):Choice
        data class Missing(val reason:String):Choice
    }
    fun choose(page:YouTubeUi.Browse):Choice {
        if(surface==Surface.HOME&&page.results)return Choice.Missing("I see search results. Open YouTube Home first.")
        if(surface==Surface.RESULTS&&!page.results)return Choice.Missing("I see YouTube Home. Open the search results first.")
        return when(this){
            is Play->{
                val video=page.videos.getOrNull(index-1)?:return Choice.Missing(
                    "I can see "+page.videos.size+(if(page.videos.size==1)" video" else " videos")+" on "+page.location()+".")
                val control=video.click?:return Choice.Missing("YouTube didn't expose a Play action for that video.")
                Choice.Ready(control,video.title)
            }
            is Scroll->Choice.Ready(page.scroll?:return Choice.Missing("YouTube didn't expose scrolling for this list."))
        }
    }

    companion object {
        private const val yt = "you ?tube(?: vr)?"
        private const val page = "(?:(?:main )?home(?: ?page| screen| feed| tab)?|feed|(?:search )?results(?: page)?)"
        private const val location = "(?:(?:the|my) )?(?:$yt(?:'s)? $page|$page(?: (?:on|of|in) (?:the )?$yt(?: app)?)?)"
        private val youtube = Regex(yt)
        private val leading = Regex("(?:(?:in|on|from) )?($location)[,:]? (.+)")
        private val trailing = Regex("(.+?) (?:on|from|in|of|through) ($location)")
        private val scrollPage = Regex("scroll ($location) (up|down)")
        private val scrollDirection = Regex("scroll (up|down) ($location)")
        private val scroll = Regex("scroll (up|down)")
        private val appFirst = Regex("(?:(?:on|in) )?(?:the )?$yt(?: app)?[,:]? (.+)")
        private val appLast = Regex("(.+?) (?:on|in|from) (?:the )?$yt(?: app)?")
        private val scrollApp = Regex("scroll (?:the )?$yt(?: app)? (up|down)")
        private const val video = "(?:video|links?)"
        private val namedItem = Regex("""\b$yt(?:'s)? ($video|search result)\b""")
        private val mediaNoun = Regex("""\b$video\b""")
        private val select = Regex("""(?:(play|select|choose|pick|open|watch|switch to|change to|put on|show me) )?(?:the )?(?:($video|search result|result) )?(number |no\.? |# ?)?([a-z0-9]+)(?: (?:visible )?($video|search result|result|one))?(?: instead)?""")

        private enum class Scope { EXPLICIT_APP, STANDALONE, FOCUSED }

        fun parse(text: String, focused: Boolean = false): YouTubeBrowse? =
            read(text, if (focused) Scope.FOCUSED else Scope.EXPLICIT_APP)

        /** Reserve a media-specific request locally even when focus is unknown.
         * Ambiguous choices and generic scrolls still need a bound player. */
        fun standalone(text: String): YouTubeBrowse? = read(text, Scope.STANDALONE)

        private fun read(text: String, scope: Scope): YouTubeBrowse? {
            if (text.length !in 5..160 || text.any(Char::isISOControl)) return null
            val request = PlayerWindowRequest.normalize(text)
            val allowPage = scope != Scope.EXPLICIT_APP
            leading.matchEntire(request)?.destructured?.let { (place, action) ->
                return scoped(place, PlayerWindowRequest.normalize(action), allowPage)
            }
            trailing.matchEntire(request)?.destructured?.let { (action, place) ->
                return scoped(place, action, allowPage)
            }
            scrollPage.matchEntire(request)?.destructured?.let { (place, direction) ->
                return scoped(place, "scroll $direction", allowPage)
            }
            scrollDirection.matchEntire(request)?.destructured?.let { (direction, place) ->
                return scoped(place, "scroll $direction", allowPage)
            }
            if (namedItem.containsMatchIn(request))
                return action(request.replaceFirst(namedItem, "$1"), Surface.VISIBLE)
            appFirst.matchEntire(request)?.let { return action(it.groupValues[1], Surface.VISIBLE) }
            appLast.matchEntire(request)?.let { return action(it.groupValues[1], Surface.VISIBLE) }
            scrollApp.matchEntire(request)?.let { return Scroll(it.groupValues[1] == "down") }
            if (scope == Scope.FOCUSED || scope == Scope.STANDALONE && mediaNoun.containsMatchIn(request))
                return action(request, Surface.VISIBLE)
            return null
        }

        private fun scoped(place: String, words: String, allowPage: Boolean): YouTubeBrowse? {
            if (!allowPage && !youtube.containsMatchIn(place)) return null
            return action(words, if ("results" in place) Surface.RESULTS else Surface.HOME)
        }

        private fun action(words: String, surface: Surface): YouTubeBrowse? {
            scroll.matchEntire(words)?.let { return Scroll(it.groupValues[1] == "down", surface) }
            val (verb, before, marker, word, after) = select.matchEntire(words)?.destructured ?: return null
            val index = PlayerWindowRequest.index(word) ?: return null
            if (before.isNotEmpty() && after.isNotEmpty()) return null
            // "The second one" and "video number two" identify rows. A bare
            // number or an unqualified title like "play One" does not.
            if (verb.isEmpty() && before.isEmpty() && after.isEmpty()) return null
            val ordinal = word.endsWith("th") || word.endsWith("st") ||
                word.endsWith("nd") || word.endsWith("rd")
            if (!ordinal && marker.isEmpty() && before.isEmpty() &&
                !(word.first().isDigit() && verb in setOf("play", "select", "choose", "pick"))) return null
            val result = before.endsWith("result") || after.endsWith("result")
            if (result && surface == Surface.HOME) return null
            return Play(index, if (result) Surface.RESULTS else surface)
        }
    }
}

internal fun YouTubeUi.Browse.location()=if(results)"YouTube search results" else "YouTube Home"
