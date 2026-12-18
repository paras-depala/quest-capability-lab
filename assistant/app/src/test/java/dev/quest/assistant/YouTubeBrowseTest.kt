package dev.quest.assistant

import dev.quest.assistant.YouTubeBrowse.Play
import dev.quest.assistant.YouTubeBrowse.Scroll
import dev.quest.assistant.YouTubeBrowse.Surface
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class YouTubeBrowseTest {
    @Test fun namedSurfacesKeepTheirMeaningWithOrWithoutFocus() {
        for ((words, expected) in listOf(
            "Scroll down the YouTube homepage" to Scroll(true, Surface.HOME),
            "Scroll down on the YouTube main home screen" to Scroll(true, Surface.HOME),
            "YouTube main home screen, play the sixth video" to Play(6, Surface.HOME),
            "Hey Rosie, can you scroll up on the YouTube home page?" to Scroll(false, Surface.HOME),
            "Scroll YouTube’s home feed down" to Scroll(true, Surface.HOME),
            "On YouTube Home, play the first video." to Play(1, Surface.HOME),
            "Play video number 2 from my YouTube feed" to Play(2, Surface.HOME),
            "Select the 3rd one on the home screen of YouTube VR" to Play(3, Surface.HOME),
            "Scroll up through the You Tube search results" to Scroll(false, Surface.RESULTS),
            "In the YouTube search results, select result number twelve" to Play(12, Surface.RESULTS),
            "Play the second YouTube search result" to Play(2, Surface.RESULTS),
            "Open the 11th video from the results on YouTube" to Play(11, Surface.RESULTS)
        )) for (focused in listOf(false, true)) assertEquals(words, expected, YouTubeBrowse.parse(words, focused))
    }

    @Test fun namedAppCommandsStillWaitForARealVisibleList() {
        for((words,action) in listOf("Play the first video on YouTube" to Play(1),
            "Scroll down on YouTube" to Scroll(true),"Scroll YouTube up" to Scroll(false),
            "YouTube, select the 3rd video" to Play(3))) {
            assertEquals(action,PlayerWindowRequest.parse(words))
            assertEquals(ForegroundRequest.Window(action),ForegroundRequest.resolve(words))
            assertEquals(VoiceTurn.Prompt(words),VoiceTurnRouter.route(QuietTranscript(words,.45f,.10f),false,false,true))
            assertEquals(ForegroundRequest.Unclear,ForegroundRequest.resolve(words,review=true))
        }
    }

    @Test fun unqualifiedChoicesNeedYouTubeFocusAndUseOneBasedPositions() {
        for ((words, expected) in listOf(
            "Scroll down" to Scroll(true), "Rosie, scroll up please!" to Scroll(false),
            "Select the first video" to Play(1), "The second one" to Play(2),
            "Please play video number 2." to Play(2), "Play video three" to Play(3),
            "Choose the 4th visible video" to Play(4), "Play video #5" to Play(5),
            "Pick video No. 6" to Play(6), "Select 7" to Play(7), "Play 8" to Play(8),
            "Play the twentieth one" to Play(20), "Play the 21st video" to Play(21),
            "Play the 112th video" to Play(112), "Play video number 999" to Play(999),
            "Scroll down on the home page" to Scroll(true, Surface.HOME),
            "Choose the third search result" to Play(3, Surface.RESULTS)
        )) {
            assertNull(words, YouTubeBrowse.parse(words))
            assertEquals(words, expected, YouTubeBrowse.parse(words, focused = true))
        }
    }

    @Test fun sidebarAppControlSearchAndStremioRemainSeparate() {
        for (words in listOf(
            "Open YouTube", "Close YouTube", "Close the sidebar", "Scroll down in the YouTube sidebar",
            "Play the second video in the sidebar", "Play the first video on the YouTube home sidebar",
            "Next video", "Go back and play the first video", "Next episode", "Play the next video on YouTube Home",
            "Search YouTube for first video", "Look for the first result", "Play One on YouTube",
            "Play the first video on Stremio", "Play episode 2", "Select the first audio track",
            "Play the second movie", "Option two", "Choose option 2", "Play the third version"
        )) for (focused in listOf(false, true)) assertNull(words, YouTubeBrowse.parse(words, focused))
    }

    @Test fun bareAnswersMalformedNumbersAndMixedTurnsNeverAct() {
        for (words in listOf(
            "yes", "approve", "one", "second", "2", "number two", "Play One", "Play two videos",
            "Play the 0th video", "Select the 11st video", "Choose the 22th result", "Play video number 1000",
            "Play video #01", "Play video 1.5", "Play video -2", "Play the first or second video",
            "Play the first ad", "Play the first video then scroll down", "Scroll down and select the first video",
            "On YouTube Home, do not play the 2nd video", "Scroll down\non YouTube Home",
            "Say scroll down", "How do I scroll down?", "Scroll down on YouTube Home and close it",
            "Select the first search result on the YouTube home page", "Play the first video on YouTube Home for $5"
        )) for (focused in listOf(false, true)) assertNull(words, YouTubeBrowse.parse(words, focused))
    }
}
