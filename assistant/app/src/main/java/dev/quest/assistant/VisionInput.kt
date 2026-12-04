package dev.quest.assistant

import org.json.JSONArray
import org.json.JSONObject
import java.util.Base64

/** Only a deliberately reviewed local JPEG is accepted. No image URL fetching. */
internal object VisionInput {
    const val MAX_BYTES=1_000_000
    fun valid(jpeg:ByteArray):Boolean=jpeg.size in 4..MAX_BYTES&&
        jpeg[0]==0xff.toByte()&&jpeg[1]==0xd8.toByte()&&
        jpeg[jpeg.lastIndex-1]==0xff.toByte()&&jpeg[jpeg.lastIndex]==0xd9.toByte()
    fun message(prompt:String,jpeg:ByteArray):JSONObject {
        require(valid(jpeg)&&prompt.isNotBlank()&&prompt.length<=24_000)
        val parts=JSONArray()
            .put(JSONObject().put("type","input_text").put("text",prompt))
            .put(JSONObject().put("type","input_image")
                .put("image_url","data:image/jpeg;base64,"+Base64.getEncoder().encodeToString(jpeg))
                .put("detail","high"))
        return JSONObject().put("role","user").put("content",parts)
    }
}
