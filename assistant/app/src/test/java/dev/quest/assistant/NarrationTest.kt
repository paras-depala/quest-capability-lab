package dev.quest.assistant

import org.junit.Assert.*
import org.junit.Test

class NarrationTest {
    @Test fun textOnlyStoryBypassesTheToolRoundTrip(){
        assertTrue(Narration.requested("Could you please tell me a really long story?"))
        assertTrue(Narration.requested("Read me a bedtime story"))
        assertFalse(Narration.requested("Play Toy Story on Stremio"))
        assertFalse(Narration.requested("Open my story app"))
        assertFalse(Narration.requested("What is a story?"))
    }

    @Test fun speedReferencePlaysAsOneClipWithoutDelayingNormalOpenings(){
        val preview=RosieEnglish.PREVIEW
        assertEquals(12,preview.split(" ").size)
        assertEquals(preview,Narration.quickParts(preview).single())
        val reply="The next episode is ready. Would you like to play it now?"
        val clips=Narration.quickParts(reply).toList()
        assertEquals(Narration.opening(reply),clips.first())
        assertEquals(reply,clips.joinToString(" "))
    }

    @Test fun firstSentenceBeforeCompletionAndNoDuplicateTail(){
        val feed=Narration()
        val intro="The moon was missing."
        val tail="Nobody knew where it had gone. The stars gathered around the empty spot and waited."
        feed.update("$intro Nobody")
        val iter=feed.parts{true}.iterator()
        assertEquals(intro,iter.next())
        feed.update("$intro $tail",true)
        assertEquals(tail,iter.asSequence().joinToString(" "))
        assertEquals(0,Narration.boundary("Unfinished",true,false))
        assertEquals("Hello.",Narration.quickParts("Hello.").single())
        assertTrue(Narration.quickParts("word ".repeat(300)).first().length<=48)
    }

    @Test fun cancellationEndsTheFeedWithoutWaitingForAnotherDelta(){
        val feed=Narration()
        var current=true
        feed.update("The lights went out. Then an owl hooted.")
        val iter=feed.parts{current}.iterator()
        assertEquals("The lights went out.",iter.next())
        current=false
        assertFalse(iter.hasNext())
    }

    @Test fun movieSelectionByNumberOrNameIsBoundToASingleFilm(){
        val a=MovieMenu.Version("tt1234567",1968,"George A. Romero","Duane Jones")
        val b=MovieMenu.Version("tt7654321",1990,"Tom Savini","Tony Todd")
        val menu=MovieMenu("Example",listOf(a,b))
        for(words in listOf("The first one","option 1","one","play the one with Duane Jones","Romero")){
            assertEquals(words,EpisodeSelection.Movie(1968,a.id),menu.choose(words)?.episode)
        }
        assertEquals(EpisodeSelection.Movie(1990,b.id),menu.choose("the second one please")?.episode)
        for(words in listOf("not the first one","cancel","four","play both","tell me about option two")){
            assertNull(menu.choose(words))
        }
        assertNull(MovieMenu("Example",listOf(a,b.copy(actor="Duane Jones"))).choose("Jones"))
    }
}
