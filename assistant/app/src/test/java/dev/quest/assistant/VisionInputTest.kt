package dev.quest.assistant

import org.junit.Assert.*
import org.junit.Test
class VisionInputTest{
    private val jpeg=byteArrayOf(0xff.toByte(),0xd8.toByte(),1,2,0xff.toByte(),0xd9.toByte())
    @Test fun attachesOnlyReviewedJpeg(){
        val message=VisionInput.message("What is visible?",jpeg)
        assertEquals("user",message.getString("role"))
        val parts=message.getJSONArray("content")
        assertEquals("input_text",parts.getJSONObject(0).getString("type"))
        val image=parts.getJSONObject(1)
        assertEquals("input_image",image.getString("type"))
        assertTrue(image.getString("image_url").startsWith("data:image/jpeg;base64,"))
    }
    @Test fun rejectsInvalidAndOversized(){
        assertFalse(VisionInput.valid(byteArrayOf(1,2,3,4)))
        assertFalse(VisionInput.valid(ByteArray(VisionInput.MAX_BYTES+1)))
        assertTrue(VisionInput.valid(jpeg))
    }
}
