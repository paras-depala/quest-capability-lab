package dev.quest.assistant

import org.junit.Assert.*
import org.junit.Test

class RosieEnglishTest {
    @Test fun englishPhonesAndTokenBoundaries(){
        val phones="hh1 ey1 ,|y1 uw1 .|g1 uh1 d1 |t ax |hh1 ae1 v1 |y uw |b1 ae1 k1 .|"
        assertEquals("hˈeɪ , jˈuː . ɡˈʊd tə hˈæv ju bˈæk .",RosieEnglish.ipa(phones))
        assertEquals("ɹˈoʊzi",RosieEnglish.ipa("r1 ow1 z iy |"))
        val tokens=RosieEnglish.tokens("hh1 ey1 ,|")
        assertEquals(0L,tokens.first())
        assertEquals(10L,tokens[tokens.lastIndex-1])
        assertEquals(0L,tokens.last())
        assertEquals(16L,tokens[tokens.lastIndex-3])
        assertTrue(tokens.all { it in 0L..177L })
        for(input in listOf("", " | ,|","pau |","aa1 ".repeat(400))) {
            assertTrue(runCatching{ RosieEnglish.tokens(input) }.isFailure)
        }
    }

    @Test fun chunksAreBoundedAndKeepThePreviewTogether(){
        assertEquals(listOf(RosieEnglish.PREVIEW),RosieEnglish.parts(RosieEnglish.PREVIEW))
        val sample="This **answer** has a few words. ".repeat(32)
        val parts=RosieEnglish.parts(sample)
        assertTrue(parts.size>1)
        assertTrue(parts.all {it.length in 1..140})
        assertEquals(sample.replace("*","").trim(),parts.joinToString(" "))
        assertTrue(RosieEnglish.parts("   ").isEmpty())
    }

    @Test fun finiteLeveledPcmWithHeadroom(){
        val signal=FloatArray(24000){ if(it in 300..16000)(.3*kotlin.math.sin(it*.06)+.04).toFloat() else 0f }
        val samples=RosieEnglish.pcm(signal)
        assertTrue(samples.size in 16000..23999)
        assertEquals(0,samples.first().toInt())
        assertEquals(0,samples.last().toInt())
        assertTrue(samples.maxOf { kotlin.math.abs(it.toInt()) } in 1000..31130)
        assertTrue(runCatching{ RosieEnglish.pcm(FloatArray(24000)) }.isFailure)
        assertTrue(runCatching{ RosieEnglish.pcm(FloatArray(8000){ Float.NaN }) }.isFailure)
    }
}
