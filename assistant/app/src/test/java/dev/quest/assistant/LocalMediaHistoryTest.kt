package dev.quest.assistant

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class LocalMediaHistoryTest {
    @Test fun aLocalChoiceShowsInBothSurfacesWithoutEnteringTheNextPrompt(){
        val rows=JSONArray()
        for(i in 1..23)rows.put(JSONObject().put("role","user").put("content","Turn $i"))
        LocalMediaHistory.append(rows,"Select the second link.","No visible list.","Chat")
        LocalMediaHistory.append(rows,"Skip the advert.","No Skip button.","Work")
        val restored=JSONArray(rows.toString())
        assertEquals(27,restored.length())
        assertEquals("Select the second link.",restored.getJSONObject(23).getString("content"))
        assertEquals("assistant",restored.getJSONObject(24).getString("role"))
        assertEquals("Work",restored.getJSONObject(26).getString("avatar"))
        val past=LocalMediaHistory.forModel(restored)
        assertEquals(20,past.length())
        for(i in 0..19)assertEquals("Turn "+(i+4),past.getJSONObject(i).getString("content"))
        assertEquals(27,restored.length())
    }

    @Test fun onlyLocalRequestsAndAnEmptyConversationProduceNoModelContext(){
        val rows=JSONArray()
        assertEquals(0,LocalMediaHistory.forModel(rows).length())
        LocalMediaHistory.append(rows,"Scroll down","Scrolled down on YouTube Home.","Chat")
        assertEquals(0,LocalMediaHistory.forModel(rows).length())
    }
}
