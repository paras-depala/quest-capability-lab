package dev.quest.assistant

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PanelResizeRequestTest {
    private fun expect(app: String?, delta: Int, vararg words: String) {
        words.forEach { assertEquals(it, PanelResizeRequest(app, delta), PanelResizeRequest.parse(it)) }
    }
    private fun reject(vararg words: String) {
        words.forEach { assertNull(it, PanelResizeRequest.parse(it)) }
    }

    @Test fun namedTargetsAndSpeechVariants() {
        expect("stremio", 50, "Make Stremio 50% bigger",
            "Hey Rosie, could you please make the Streamio 2 D screen fifty per cent larger?",
            "Increase the size of Stremio by 50 percent",
            "Make the Stremio 2D window bigger by fifty percent.",
            "Enlarge Stromio two D by 50 %", "Increase Stremio's window size by 50%",
            "Make Stremio’s screen bigger by fifty per cent")
        expect("youtube", -25, "Make You Tube smaller", "Shrink YouTube VR by twenty-five percent")
        expect("meta quest browser", 35, "Make the Meta Quest Browser panel thirty five percent larger")
        expect("netflix", -12, "Decrease the size of the Netflix window by twelve percent")
    }

    @Test fun genericTargetsStayImplicit() {
        expect(null, 25, "Make it larger", "Make this bigger", "Make the screen bigger",
            "Enlarge the current app window", "Make the app screen larger please",
            "Increase the size of the currently open app")
        expect(null, -25, "Make that smaller", "Shrink my window", "Reduce this panel size")
        expect(null, -50, "Make this window fifty percent smaller", "Decrease screen size by 50%",
            "Make the currently opened app screen fifty per cent smaller")
    }

    @Test fun boundsAreSignedDeltas() {
        expect(null, 100, "Make it one hundred percent larger", "Grow the window by 100%")
        expect(null, -75, "Make this screen seventy-five percent smaller", "Shrink it by 75%")
        expect("stremio", 1, "Make Stremio one percent bigger")
        expect(null, -1, "Make it smaller by 1%")
        reject("Shrink it by 76%", "Grow it by 101%", "Make it zero percent larger",
            "Make the screen 0% smaller", "Make it 100% smaller", "Make it 500000% bigger",
            "Make it 0.5% bigger", "Make it 10.5% bigger", "Make it -50% bigger",
            "Make it minus fifty percent smaller", "Make it 50 bigger", "Make it # bigger",
            "Make it 50% bigger by 10%", "Increase the screen to 50%", "Increase screen by 10.5 percent")
    }

    @Test fun rejectContentSpeechAndMultipleCommands() {
        reject("Make the subtitles 50% bigger", "Increase Stremio volume by 5%",
            "Make this video bigger", "Make Stremio text 25 percent smaller", "Increase brightness",
            "Make the picture bigger", "Play a bigger video", "Search YouTube for make Stremio 50% bigger",
            "Make Stremio and YouTube bigger", "Make Stremio bigger then pause",
            "Don't make Stremio 50% bigger", "Make it bigger if possible", "Is Stremio 50% bigger?",
            "How do I make the screen larger?", "Tell me how to increase the screen size",
            "\"Make Stremio 50% bigger\"", "Make \"Stremio\" bigger", "Make Stremio\n50% bigger",
            "Make the screen larger; open YouTube", "Make it bigger and then smaller")
    }
}
