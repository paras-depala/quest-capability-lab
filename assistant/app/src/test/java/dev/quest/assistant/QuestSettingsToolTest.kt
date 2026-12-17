package dev.quest.assistant

import java.util.concurrent.atomic.AtomicBoolean
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class QuestSettingsToolTest {
    private val earbuds = "Take me to the place where I can pair my earbuds"
    private val pages = listOf("bluetooth")
    private fun call(page: String = "bluetooth") = JSONObject()
        .put("type", "function_call").put("name", QuestSettingsTool.NAME).put("namespace", "quest")
        .put("status", "completed").put("call_id", "request_1")
        .put("arguments", JSONObject().put("page", page).toString())

    @Test fun indirectNavigationOffersOnlyTheRelevantPage() {
        val prompts = mapOf(
            "Get me into the general headset settings" to "settings",
            "Could you bring up the screen for choosing my Wi-Fi network?" to "wifi",
            earbuds to "bluetooth",
            "Put me on the page where I can change how bright the screen looks" to "display",
            "Rosie, please guide me to the controls for my speaker volume" to "sound",
            "Can you get me to wherever I can tweak how loud my headset is?" to "sound",
            "Bring up that bit in settings for the sound on my Quest" to "sound",
            "Could you bring me to the bit where I manage my alerts?" to "notifications",
            "Show me where I can see what's taking up space" to "storage",
            "Take me to the section for assistive features" to "accessibility",
            "I'd like to get to the power saving options" to "battery",
            "Let me see the page for managing my installed apps" to "apps",
            "Bring me to where I can choose which apps can notify me" to "notifications",
            "Navigate to the tab for hand tracking" to "hands"
        )
        for ((text, page) in prompts) {
            assertEquals(text, listOf(page), QuestSettingsTool.pages(text))
            assertEquals(page.uppercase(), QuestSettingsTool.target(page)?.name)
        }
    }

    @Test fun noFallbackForDirectCommandsQuestionsOrMixedIntents() {
        for (text in listOf("Open Wi-Fi settings", "Open settings", "Turn off Bluetooth", "Volume down",
            "Open Files", "Show downloads", "Show me the page for developer settings",
            "How do I pair earbuds?", "Show me how to pair my earbuds", "Don't $earbuds",
            "Show me how I can manage my alerts in settings", "Show me what sound settings are",
            "I want my headset sound", "Show me my Quest alerts", "Show me the audio tracks page",
            "Open audio menu", "Take me to the part where I can adjust sound in YouTube",
            "Bring up the bit for my alerts but not my apps", "Show me the audio settings on my phone",
            "If I ask, $earbuds", "He said $earbuds", "\"$earbuds\"", "Explain '$earbuds'",
            "Open the page for 'Bluetooth'", "Open the page for Wi-Fi and Bluetooth", "$earbuds or Wi-Fi",
            "Open the page for audio in Stremio", "Search YouTube for $earbuds", "Play the sound menu",
            "Show me the place where I cannot pair earbuds", "$earbuds\n", "$earbuds then mute",
            "Open the app settings for YouTube", "Show me the settings for https://example.invalid")) {
            assertTrue(text, QuestSettingsTool.pages(text).isEmpty())
        }
    }

    @Test fun scopedSchemaDoesNotExpandGeneralToolsOrBridge() {
        for (background in listOf(false, true)) {
            val functions = DeviceTools.definitions(true, true, true, background, settingsPages = pages)
                .getJSONObject(0).getJSONArray("tools")
            assertEquals(1, functions.length())
            val tool = functions.getJSONObject(0)
            assertEquals(QuestSettingsTool.NAME, tool.getString("name"))
            assertTrue(tool.getBoolean("strict"))
            val schema = tool.getJSONObject("parameters")
            assertFalse(schema.getBoolean("additionalProperties"))
            assertEquals("""["page"]""", schema.getJSONArray("required").toString())
            assertEquals("""["bluetooth"]""", schema.getJSONObject("properties")
                .getJSONObject("page").getJSONArray("enum").toString())
        }
        for (definitions in listOf(DeviceTools.definitions(true), DeviceTools.definitions(false, settingsPages = pages),
            DeviceTools.definitions(true, settingsPages = listOf("files")),
            DeviceTools.definitions(true, mediaChoice = "pause", settingsPages = pages))) {
            assertFalse(definitions.toString().contains(QuestSettingsTool.NAME))
        }
        assertNull(DeviceTools.parse(call()))
        assertNull(DeviceTools.bridgeAction(QuestSettingsTool.NAME, "bluetooth"))
        assertTrue(DeviceTools.isAppTool(DeviceAction(QuestSettingsTool.NAME, "bluetooth")))
        assertFalse(DeviceTools.valid(DeviceAction(QuestSettingsTool.NAME, "assistant")))
    }

    private var requests = 0
    private val effects = mutableListOf<DeviceAction>()
    private fun run(vararg calls: JSONObject, prompt: String = earbuds, scope: List<String> = pages,
                    role: String = "user", reply: String = "Requested Bluetooth settings."): AgentAnswer {
        val input = JSONArray().put(JSONObject().put("role", "user").put("content", earbuds))
            .put(JSONObject().put("role", role).put("content", prompt))
        return NativeAgent.run(input, AtomicBoolean(false), {
            requests++
            ModelTurn("I switched on Bluetooth.", JSONArray(calls.toList()))
        }, NativeExecutor { action, _ ->
            effects.add(action)
            ActionResult("unconfirmed", reply)
        }, settingsPages = scope)
    }

    @Test fun oneCallEndsWithOnlyLocalReceiptOrFallback() {
        for (reply in listOf("Requested Bluetooth settings.", "Open Settings in Navigator.")) {
            requests = 0
            effects.clear()
            val answer = run(call(), reply = reply)
            assertEquals(reply, answer.text)
            assertTrue(answer.hasToolResults)
            assertEquals(1, requests)
            assertEquals(listOf(DeviceAction(QuestSettingsTool.NAME, "bluetooth")), effects)
        }
    }

    @Test fun noExecutionWithoutCurrentMatchingRequestAndOneCompletedDirectCall() {
        run()
        run(call(), call())
        run(call(), scope = emptyList())
        run(call(), role = "assistant")
        run(call(), prompt = "Please explain Bluetooth.")
        run(call(), prompt = "Take me to the tab for alerts")
        run(call(), scope = listOf("bluetooth", "wifi"))
        for (invalid in listOf(call("wifi"), call("files"), call("com.android.settings"), call(""),
            call().put("name", "get_status"), call().put("namespace", "other"), call().put("call_id", "bad id"),
            call().put("caller", JSONObject().put("type", "programmatic")), call().put("async", true),
            call().put("call_id", 1), call().put("caller", "programmatic"),
            call().put("arguments", """{"page":"wifi","page":"bluetooth"}"""),
            call().put("status", "pending"), call().put("arguments", """{"page":1}"""),
            call().put("arguments", """{"page":"bluetooth","toggle":true}"""))) run(invalid)
        assertTrue(effects.isEmpty())
    }
}
