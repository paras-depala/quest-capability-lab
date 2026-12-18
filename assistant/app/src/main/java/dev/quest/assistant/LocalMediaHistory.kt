package dev.quest.assistant

import org.json.JSONArray
import org.json.JSONObject

/** Receipts stay in the same conversation and follow its encryption, retention
 * and deletion policy. They are never examples for the conversational model. */
internal object LocalMediaHistory {
    private const val local="localMedia"
    fun append(rows:JSONArray,prompt:String,reply:String,persona:String){
        rows.put(JSONObject().put("role","user").put("content",prompt.trim().take(160)).put(local,true))
        rows.put(JSONObject().put("role","assistant").put("avatar",persona).put("content",reply).put(local,true))
    }
    fun forModel(rows:JSONArray):JSONArray {
        val past=JSONArray()
        val recent=(rows.length()-1 downTo 0).asSequence().mapNotNull{rows.optJSONObject(it)}
            .filterNot{it.optBoolean(local,false)}.take(20).toList()
        for(row in recent.asReversed())
            past.put(JSONObject().put("role",row.optString("role")).put("content",row.optString("content").take(40_000)))
        return past
    }
}
