package dev.quest.assistant

import dev.quest.assistant.QuestCommand.Open
import java.util.Locale

/** Only a current request to navigate to a settings page can offer this tool. */
internal object QuestSettingsTool {
    const val NAME = "open_quest_settings"
    const val INSTRUCTIONS = "For a clear request to visit the offered Quest settings page now, " +
        "call quest.open_quest_settings once. This includes asking for the place to make a change yourself. " +
        "Do not call for advice, examples or instructions to make a change on the user's behalf. " +
        "The shortcut only requests navigation. It cannot read or change settings."

    // A positive vocabulary allows varied word order without executing instructions
    // embedded in quotes, other app names, negations or additional clauses.
    private val topics = buildMap<String, Open> {
        fun add(page: Open, words: String) = words.split(' ').forEach { put(it, page) }
        add(Open.WIFI, "wifi internet network networks")
        add(Open.BLUETOOTH, "bluetooth earbuds headphones earphones airpods")
        add(Open.DISPLAY, "display brightness bright dim brighter dimmer")
        add(Open.SOUND, "sound sounds audio volume loud louder speakers speaker")
        add(Open.STORAGE, "storage space disk")
        add(Open.ACCESSIBILITY, "accessibility assistive")
        add(Open.BATTERY, "battery power")
        add(Open.APPS, "app apps application applications")
        add(Open.NOTIFICATIONS, "alert alerts notification notifications notify")
        add(Open.HANDS, "hand hands")
    }
    // Deliberately separate from the full Open enum. Files and future destinations stay local.
    private val targets = (topics.values + Open.SETTINGS).associateBy { it.name.lowercase(Locale.ROOT) }
    fun target(page: String): Open? = targets[page]

    private val lead = Regex("""^(?:(?:hey )?(?:rosie|assistant),? )?(?:please )?(?:(?:can|could|would|will) you (?:please |just )?)?""")
    private val navigate = Regex("""^(?:(?:take|bring|get|send|guide|lead|point|direct) me (?:back |over )?(?:to|into|towards)|put me (?:on|in)|(?:go|navigate|switch) to|pull up|bring up|open(?: up)?|show me|find me|let me see|i(?:'d like| would like| need| want)(?: to (?:see|access|get to|go to))?) """)
    private val locations = "where wherever bit part place page screen menu panel tab section area controls options preferences settings".split(' ').toSet()
    private val devices = setOf("headset", "quest", "device", "system")
    private val filler = ("the my this that those a an another new different to for me i can could it is are looks " +
        "on in of with how which lets handles manages main general quick setup access " +
        "tweak adjust change manage control choose configure set up check see select pair connect switch " +
        "pairing connecting managing changing choosing adjusting tweaking " +
        "wireless connection devices installed all management features free taking what's what " +
        "saver saving life tracks tracking send").split(' ').toSet()
    private val appAlerts = Regex("""\b(?:app (?=notifications|alerts)|which apps can (?=notify|send))""")
    private val advice = Regex("""\b(?:how (?!loud\b|bright\b|dim\b|(?:my quest|the headset) tracks\b)|what (?!is taking up space\b))""")

    fun pages(text: String): List<String> {
        if (text.length !in 5..180 || text.any { it.isISOControl() } || QuestCommand.parse(text) != null)
            return emptyList()
        val words = text.trim().lowercase(Locale.ROOT).replace('’', '\'')
            .replace("wi-fi", "wifi").replace("wi‑fi", "wifi").replace("wi fi", "wifi")
            .replace(Regex(" +"), " ").trimEnd('.', '?', '!').replaceFirst(lead, "")
            .removeSuffix(" please").removeSuffix(" for me")
        if (!navigate.containsMatchIn(words) || advice.containsMatchIn(words)) return emptyList()
        val request = words.replaceFirst(navigate, "").replace("quest 3", "quest").replace(appAlerts, "")
        val tokens = request.split(' ')
        val system = tokens.any { it in devices }
        if (tokens.none { it in locations }) return emptyList()
        if (tokens.any { it !in topics && it !in locations && it !in devices && it !in filler }) return emptyList()
        val choices = tokens.mapNotNull { topics[it] }.distinct()
        val page = when {
            choices.isEmpty() && system && "settings" in tokens -> Open.SETTINGS
            choices.size == 1 -> choices.single()
            else -> return emptyList()
        }
        // An audio menu can refer to the current player.
        if (page != Open.HANDS && ("tracks" in tokens || "tracking" in tokens)) return emptyList()
        if (page == Open.SOUND && !system && "menu" in tokens && "settings" !in tokens) return emptyList()
        return listOf(page.name.lowercase(Locale.ROOT))
    }
}
