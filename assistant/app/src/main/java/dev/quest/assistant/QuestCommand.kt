package dev.quest.assistant

import java.util.Locale

internal sealed interface LevelChange {
    data object Read : LevelChange
    data class Set(val percent: Int, val up: Boolean? = null) : LevelChange
    data class Adjust(val percent: Int?, val up: Boolean) : LevelChange
    data class Mute(val muted: Boolean) : LevelChange
}

/** One explicit local request. Never extract an action from a search, quotation or explanation. */
internal sealed interface QuestCommand {
    data class Volume(val change: LevelChange) : QuestCommand
    data class Brightness(val change: LevelChange) : QuestCommand
    enum class Info : QuestCommand { BATTERY, CHARGING, STORAGE, INTERNET, WIFI, AUDIO, SUMMARY }
    enum class Open : QuestCommand {
        SETTINGS, WIFI, BLUETOOTH, DISPLAY, SOUND, STORAGE, ACCESSIBILITY, BATTERY, APPS,
        NOTIFICATIONS, HANDS, FILES, DOWNLOADS, MEDIA, ASSISTANT
    }
    enum class Help : QuestCommand { RECENTER, PASSTHROUGH, POWER, SEPARATE, LEVEL }

    companion object {
        private val spaces = Regex(" +")
        private val lead = Regex("""^(?:(?:hey |ok |okay )?(?:rosie|(?:quest )?assistant)[,:]? )?(?:please,? )?(?:(?:can|could|would|will) you,? )?(?:please,? )?""")
        private val separator = Regex("""(?:, *|; *| (?:and(?: then)?|then|or) )""")
        private val readings = listOf(
            Info.BATTERY to Regex("""(?:(?:what's|what is|check|show|tell me) )?(?:(?:the|my|your) )?(?:(?:quest|headset) )?battery(?: level| percentage| status)?|how much (?:battery(?: life)?|charge)(?: (?:is (?:there )?|do i have |have i got |is (?:there )?on (?:my|the) quest )?left| do i have| have i got)?|what (?:percent|percentage|level) is (?:my |the )?battery(?: at)?"""),
            Info.CHARGING to Regex("""is (?:it|this|(?:my |the )?(?:headset|quest|battery)) (?:currently )?charging|am i charging|(?:check )?charging status"""),
            Info.STORAGE to Regex("""how much (?:free |available )?(?:storage(?: space)?|space)(?: (?:is (?:there )?|do i have |have i got )?(?:left|available|free)| do i have| have i got| is there)?|(?:check |show |what's |what is )?(?:(?:my|the) )?(?:free space|free storage|available storage|storage space|remaining storage|storage status)"""),
            Info.INTERNET to Regex("""(?:am i|are we|is (?:my |the )?(?:quest|headset)) (?:online|connected(?: to the internet)?)|is (?:the |my )?internet (?:working|connected|available)|do (?:i|we) have (?:internet(?: access)?|a connection)|(?:check |show )?(?:the |my )?(?:internet|network)(?: connection| status)"""),
            Info.WIFI to Regex("""is (?:the |my )?wifi (?:on|off|connected|enabled|working)|(?:am i|are we) (?:on|connected to|using) wifi|(?:check |show )?(?:my |the )?wifi(?: connection| status)"""),
            Info.AUDIO to Regex("""where(?:'s| is) (?:the |my )?(?:audio|sound)(?: (?:going|playing|coming from))?|(?:what's|what is|check|show) (?:my |the )?(?:audio|sound) (?:output|route)|are (?:my |the )?(?:headphones|earbuds|earphones) connected|(?:am i|are we) using (?:bluetooth|headphones|the speakers)"""),
            Info.SUMMARY to Regex("""(?:what's |what is |show |check |give me )?(?:my |the )?(?:quest|headset|device|system) status|how(?:'s| is) (?:my |the )?(?:quest|headset) doing""")
        )
        private val launch = Regex("""(?:open(?: up)?|bring up|show(?: me)?|go (?:back )?to|get me (?:back )?to|take me (?:back )?to|launch|pull up|switch (?:back )?to|return to|(?:can|could|may) i (?:get to|access|see|open)) (.+)""")
        private val requestPage = Regex("""(?:i(?:'d like| would like| need| want)(?: to (?:open|see|change|adjust|access|manage|go to))?|where (?:is|are)|where's) (.+)""")
        private val locateControl = Regex("""(?:where (?:can|do) i|show me where (?:i can|to)|take me where i can) (?:adjust|change|control|manage) (.+)""")
        private val transition = Regex("""(?:(?:switch|move|go) from (.+?) to|get me out of (.+?) and (?:in)?to) (.+)""")
        private val article = Regex("""^(?:the|my) """)
        private const val PAGE = "(?:settings?|controls?|options?|preferences?)(?: page| screen| menu)?"
        private val namedPage = Regex("""(.+) $PAGE|$PAGE for (.+)""")
        private val nonLevel = Regex("""(?:$PAGE|tracks?|languages?)(?: .+)?""")
        private val radio = Regex("""(?:turn|switch) (?:the )?(wifi|bluetooth) (?:on|off)|(?:(?:turn|switch) (?:on|off)|enable|disable) (?:the )?(wifi|bluetooth)""")
        private val headphones = Regex("""(?:connect(?: to)?|pair(?: with)?) (?:my |the |new |a |some )*(?:bluetooth )?(?:headphones|earphones|earbuds|headset|speaker|airpods)|is (?:the |my )?bluetooth (?:on|off|enabled|connected)""")
        private val recenter = Regex("""re-?cent(?:er|re)(?: (?:my |the )?(?:view|orientation|viewpoint|headset|quest|position))?|reset (?:my |the )?(?:view|orientation|viewpoint|position)""")
        private val passthrough = Regex("""(?:(?:turn|switch) (?:on |off )?|enable |disable |toggle |start |exit )?(?:the )?pass ?through(?: mode)?(?: on| off)?""")
        private val power = Regex("""(?:restart|reboot|shut ?down|power off|turn off) (?:the |my )?(?:headset|quest|device|quest 3)|(?:turn|power) (?:my |the )?(?:headset|quest|device) off""")

        // Bare names are only unambiguous inside a request to locate a control or
        // move between two settings pages. "Open audio" still belongs to the player.
        private fun settingsPage(place: String, allowBare: Boolean = false): Open? {
            val name = place.replaceFirst(article, "")
            val page = namedPage.matchEntire(name)
            val topic = when {
                page != null -> (page.groupValues[1].ifEmpty { page.groupValues[2] }).replaceFirst(article, "")
                allowBare -> name
                else -> return null
            }
            return when (topic) {
                "quick", "system", "headset", "quest", "quest quick", "device" -> Open.SETTINGS
                "wifi", "network", "internet" -> Open.WIFI
                "bluetooth" -> Open.BLUETOOTH
                "display", "brightness", "screen", "display and brightness" -> Open.DISPLAY
                "audio", "sound", "sounds", "volume", "media volume" -> Open.SOUND
                "storage" -> Open.STORAGE
                "accessibility" -> Open.ACCESSIBILITY
                "battery", "power" -> Open.BATTERY
                "app", "apps", "application", "applications" -> Open.APPS
                "notification", "notifications" -> Open.NOTIFICATIONS
                "hand tracking", "hands" -> Open.HANDS
                else -> null
            }
        }

        private fun destination(words: String): Open? {
            radio.matchEntire(words)?.groupValues?.let {
                return if ("wifi" in it) Open.WIFI else Open.BLUETOOTH
            }
            if (headphones.matches(words)) return Open.BLUETOOTH
            if (words == "bring rosie back" || words == "bring back rosie") return Open.ASSISTANT
            transition.matchEntire(words)?.groupValues?.let {
                if (settingsPage(it[1].ifEmpty { it[2] }, allowBare = true) == null) return null
                return settingsPage(it[3], allowBare = true)
            }
            locateControl.matchEntire(words)?.let { return settingsPage(it.groupValues[1], allowBare = true) }
            val target = launch.matchEntire(words)?.groupValues?.get(1)
                ?: return settingsPage(requestPage.matchEntire(words)?.groupValues?.get(1) ?: words)
            if (" from " in target) {
                if (settingsPage(target.substringAfter(" from "), allowBare = true) == null) return null
                return settingsPage(target.substringBefore(" from "))
            }
            settingsPage(target)?.let { return it }
            val place = target.replaceFirst(article, "")
            return when (place) {
                "settings on my quest" -> Open.SETTINGS
                "wifi" -> Open.WIFI
                "bluetooth", "bluetooth pairing" -> Open.BLUETOOTH
                "display and brightness" -> Open.DISPLAY
                "storage" -> Open.STORAGE
                "accessibility" -> Open.ACCESSIBILITY
                "hand tracking" -> Open.HANDS
                "files", "files app", "file manager" -> Open.FILES
                "downloads", "download folder", "downloads folder" -> Open.DOWNLOADS
                "media files", "media folder" -> Open.MEDIA
                "rosie", "quest assistant", "assistant panel", "assistant" -> Open.ASSISTANT
                else -> null
            }
        }

        private const val POSSESSIVE = "(?:(?:the|my|your) )?(?:(?:headset|quest) )?"
        private const val SOUND = "(?:media volume|volume|audio volume|sound)"
        private const val BRIGHT = "(?:(?:screen |display )?brightness)"
        private const val LEVEL = "$POSSESSIVE(?:$SOUND|$BRIGHT)(?: level)?"
        private val readLevel = Regex("""(?:(?:what's|what is|check|tell me|show|show me) )?($LEVEL)(?: at| set to)?""")
        private val mute = Regex("""(unmute|mute)(?: $POSSESSIVE(?:$SOUND|audio|media|speakers))?""")
        private val toggleSound = Regex("""(?:turn|switch) (?:(?:the |my )?(?:audio|sound|speakers|volume) (on|off)|(on|off) (?:the |my )?(?:audio|sound|speakers|volume))""")
        private val setLevel = Regex("""(?:set|change|put|turn) ($LEVEL)(?: (?:to|at))?(?: (.+))?""")
        private val adjustLevel = Regex("""(increase|raise|lower|decrease|reduce|boost) ($LEVEL|(?:the )?audio)""")
        private val adjustDirection = Regex("""(?:turn |put )?($LEVEL|(?:the |my )?audio|it) (?:back )?(up|down)|(?:turn|put) (?:back )?(up|down) ($LEVEL|(?:the |my )?audio)""")
        private val adjustStyle = Regex("""make (it|$LEVEL|(?:the |my )?(?:screen|display)) (louder|quieter|softer|brighter|dimmer|darker)""")
        private val dim = Regex("""(dim|brighten)(?: (?:the |my )?(?:screen|display|headset))?""")
        private val amount = Regex(""" (by|to) (.+)$""")
        private val units = listOf("zero", "one", "two", "three", "four", "five", "six", "seven",
            "eight", "nine", "ten", "eleven", "twelve", "thirteen", "fourteen", "fifteen",
            "sixteen", "seventeen", "eighteen", "nineteen")
        private val tens = listOf("twenty", "thirty", "forty", "fifty", "sixty", "seventy", "eighty", "ninety")
        private val digits = Regex("""0|[1-9]\d{0,2}""")
        private val percent = Regex("""(?: *%| per ?cent)$""")
        private val shorthand = Regex("""(.+?) ((?:(?:${tens.joinToString("|")}|one|a) [a-z]+|[a-z0-9-]+)(?: *%| per ?cent))( (?:louder|quieter|softer|brighter|dimmer|darker))?""")
        private fun number(value: String): Int? {
            // Keep minus signs, decimals and units until after validating the entire amount.
            val word = value.replace(percent, "")
            if (digits.matches(word)) return word.toIntOrNull()?.takeIf { it in 0..100 }
            if (word == "one hundred" || word == "a hundred") return 100
            if (word in units) return units.indexOf(word)
            val parts = word.split(' ', '-')
            val tensIndex = tens.indexOf(parts[0])
            if (tensIndex < 0) return null
            val ones = if (parts.size == 1) 0 else units.indexOf(parts[1]).takeIf { it in 1..9 } ?: return null
            return if (parts.size > 2) null else (tensIndex + 2) * 10 + ones
        }

        private fun adjustment(base: String): Pair<Boolean, Boolean>? {
            adjustLevel.matchEntire(base)?.groupValues?.let {
                return ("brightness" in it[2]) to (it[1] in setOf("increase", "raise", "boost"))
            }
            adjustDirection.matchEntire(base)?.groupValues?.let {
                return ("brightness" in base) to ("up" in it)
            }
            adjustStyle.matchEntire(base)?.groupValues?.let {
                val display = it[2] in setOf("brighter", "dimmer", "darker")
                if (it[1] != "it" && display != ("brightness" in it[1] || "screen" in it[1] || "display" in it[1])) return null
                return display to (it[2] == "louder" || it[2] == "brighter")
            }
            dim.matchEntire(base)?.groupValues?.let { return true to (it[1] == "brighten") }
            return null
        }

        private fun level(display: Boolean, change: LevelChange): QuestCommand =
            if (display) Brightness(change) else Volume(change)

        private fun levels(words: String): QuestCommand? {
            when (words) {
                "how loud is it", "how loud is the volume", "how high is the volume", "what volume is it at",
                "is it muted", "is the sound muted", "is the volume muted" -> return Volume(LevelChange.Read)
                "how bright is it", "how bright is the display", "how bright is the screen" -> return Brightness(LevelChange.Read)
            }
            // Leave bare "audio" and track changes like "set audio to Japanese" to PlayerWords.
            readLevel.matchEntire(words)?.groupValues?.let {
                if (words != "sound") return level("brightness" in it[1], LevelChange.Read)
            }
            mute.matchEntire(words)?.let { return Volume(LevelChange.Mute(it.groupValues[1] == "mute")) }
            toggleSound.matchEntire(words)?.let { return Volume(LevelChange.Mute("off" in it.groupValues)) }
            val suffix = amount.find(words)
            val base = suffix?.let { words.substring(0, it.range.first) } ?: words
            adjustment(base)?.let { (display, up) ->
                if (suffix == null) return level(display, LevelChange.Adjust(null, up))
                val n = number(suffix.groupValues[2]) ?: return Help.LEVEL
                if (suffix.groupValues[1] == "to") return level(display, LevelChange.Set(n, up))
                return if (n == 0) Help.LEVEL else level(display, LevelChange.Adjust(n, up))
            }
            // Bare relative amounts need the unit. "Turn it down 10%" means ten percentage points.
            if (suffix == null) shorthand.matchEntire(words)?.groupValues?.let { parts ->
                adjustment(parts[1] + parts[3])?.let { (display, up) ->
                    val n = number(parts[2])?.takeIf { it > 0 } ?: return Help.LEVEL
                    return level(display, LevelChange.Adjust(n, up))
                }
            }
            setLevel.matchEntire(words)?.groupValues?.let {
                if (nonLevel.matches(it[2])) return null
                val n = number(it[2]) ?: return Help.LEVEL
                return level("brightness" in it[1], LevelChange.Set(n))
            }
            return null
        }

        private fun single(words: String): QuestCommand? {
            for ((info, pattern) in readings) if (pattern.matches(words)) return info
            destination(words)?.let { return it }
            if (recenter.matches(words)) return Help.RECENTER
            if (passthrough.matches(words)) return Help.PASSTHROUGH
            if (power.matches(words)) return Help.POWER
            return levels(words)
        }

        fun parse(raw: String): QuestCommand? {
            if (raw.length !in 2..180 || raw.any { it.isISOControl() || it in "\"“”‘;#@/<>=\\" }) return null
            val text = raw.trim().lowercase(Locale.ROOT).replace('’', '\'')
                .replace("wi-fi", "wifi").replace("wi‑fi", "wifi").replace("wi fi", "wifi")
                .replace("blue tooth", "bluetooth").replace(spaces, " ")
                .trimEnd('.', '!', '?').replaceFirst(lead, "").removeSuffix(" please").trimEnd(',')
            // Never split and execute the first half of a multi-action request.
            val split = separator.find(text)
            if (split != null && single(text.substring(0, split.range.first)) != null) return Help.SEPARATE
            return single(text)
        }
    }
}
