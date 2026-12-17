package dev.quest.assistant

import java.util.Locale

/** A relative change to both dimensions of one existing 2D panel. Null means the active panel. */
internal data class PanelResizeRequest(val app: String?, val percent: Int) {
    companion object {
        private val units = listOf("", "one", "two", "three", "four", "five", "six", "seven", "eight", "nine",
            "ten", "eleven", "twelve", "thirteen", "fourteen", "fifteen", "sixteen", "seventeen", "eighteen", "nineteen")
        private val tens = listOf("twenty", "thirty", "forty", "fifty", "sixty", "seventy", "eighty", "ninety")
        private val wholeTen = tens.joinToString("|")
        private val digit = units.subList(1, 10).joinToString("|")
        private val quantity = Regex("""(?<!\S)([1-9][0-9]{0,2}|one hundred|(?:$wholeTen)(?:[ -](?:$digit))?|[a-z]+)(?: *%| per ?cent)(?!\S)""")
        private val lead = Regex("""^(?:(?:hey )?(?:rosie|assistant),? )?(?:please )?(?:(?:can|could|would|will) you )?(?:please )?""")
        private val make = Regex("""make (.+?) (?:# )?(bigger|larger|smaller)(?: (?:by )?#)?""")
        private val change = Regex("""(grow|enlarge|expand|shrink|increase|decrease|reduce) (.+?)(?: (?:by )?#)?""")
        private val generic = Regex("""(?:it|this|that|size|(?:(?:my|this|that|current|active|open|(?:currently )?opened|currently open|focused) )?(?:app|window|screen|panel|app window|app screen))""")
        private val label = Regex("""[\p{L}][\p{L}\p{N}]*(?: [\p{L}\p{N}]+){0,5}""")
        private val forbidden = Regex("""\b(?:and|or|then|if|when|without|not|never|instead|before|after|also|search|watch|open|play|close|delete|buy|please|make|increase|decrease|reduce|by|to|from|plus|minus|negative|point|percent|per|cent|bigger|larger|smaller|size|text|font|subtitles?|captions?|volume|audio|sound|brightness|resolution|quality|video|movie|episode|picture|image|zoom|contents?|button|icons?)\b""")
        private val stremio = Regex("""str(?:e|ea|o)m ?io(?:[ -]?(?:2|two) ?d)?""")
        private val youtube = Regex("""you ?tube(?: vr)?""")
        private val sizePrefix = Regex("""^(?:(?:the )?size of )?(?:the )?(?:(?:window|screen|panel) (?:of|for) (?:the )?)?""")
        private val sizeSuffix = Regex("""(?:'s)? (?:app )?(?:window|screen|panel|app)$""")

        private fun number(words: String): Int? {
            words.toIntOrNull()?.let { return it }
            if (words == "one hundred") return 100
            val parts = words.split(' ', '-')
            val ten = tens.indexOf(parts[0])
            if (ten < 0) return units.indexOf(words).takeIf { it > 0 }
            return (ten + 2) * 10 + if (parts.size == 1) 0 else units.indexOf(parts[1])
        }

        fun parse(raw: String): PanelResizeRequest? {
            // Keep punctuation until after parsing. Stripping it would turn -5%, 2.5% or quoted
            // instructions into positive integer commands. # is a private amount placeholder.
            if (raw.length !in 6..180 || raw.any { it.isISOControl() || it == '#' }) return null
            val text = raw.trim().lowercase(Locale.ROOT).replace('’', '\'').replace(Regex(" +"), " ")
                .trimEnd('.', '!', '?').replaceFirst(lead, "").removeSuffix(" please").trimEnd(',')
            if (!text.startsWith("make ") && !change.matches(text)) return null
            val amount = quantity.find(text)
            val magnitude = if (amount == null) 25 else number(amount.groupValues[1]) ?: return null
            val command = if (amount == null) text else text.replaceRange(amount.range, "#")
            val directive = make.matchEntire(command)
            val (target, direction) = if (directive != null) directive.destructured.let { (t, d) -> t to d }
                else change.matchEntire(command)?.destructured?.let { (d, t) -> t to d } ?: return null
            val delta = if (direction in setOf("smaller", "shrink", "decrease", "reduce")) -magnitude else magnitude
            if (delta !in -75..100 || delta == 0) return null
            val name = target.replaceFirst(sizePrefix, "").removeSuffix(" size")
            if (generic.matches(name)) return PanelResizeRequest(null, delta)
            val app = name.replace(sizeSuffix, "").removeSuffix("'s").removePrefix("my ")
            if (stremio.matches(app)) return PanelResizeRequest("stremio", delta)
            if (youtube.matches(app)) return PanelResizeRequest("youtube", delta)
            if (!label.matches(app) || forbidden.containsMatchIn(app) ||
                app.split(' ').any { it in units || it in tens || it == "hundred" || it.toIntOrNull() != null }) return null
            return PanelResizeRequest(app, delta)
        }
    }
}
