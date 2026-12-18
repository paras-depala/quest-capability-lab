package dev.quest.assistant

import org.json.JSONArray
import org.json.JSONObject

/** All calls are ordered on the history executor. Never give this worker a mutable UI object. */
internal class HistoryArchive(private val store: Records) {
    interface Records {
        fun legacy(): JSONObject
        fun replaceLegacy(value: JSONObject)
        fun transaction(block: () -> Unit)
        fun read(owner: String, thread: String, page: Int): JSONObject?
        fun write(owner: String, thread: String, page: Int, value: JSONObject)
        fun delete(owner: String, thread: String)
    }

    data class Change(val id: String, val title: String, val updated: Long,
                      val selected: String, val turn: String? = null, val deleted: String? = null)

    private fun index(owner: String) = store.read(owner, "", 0)
    private fun empty() = JSONObject().put("threads", JSONObject())

    // Verify the complete conversion before retiring this account's old snapshot.
    // A crash between commit and cleanup leaves the new index authoritative.
    fun open(owner: String): JSONObject {
        val book = index(owner) ?: migrate(owner)
        if (book.optBoolean("retireLegacy")) {
            // The verified index and its pages are durable before the legacy account can be removed.
            // Repeating cleanup after a crash never imports older messages a second time.
            val legacy = store.legacy()
            if (legacy.has(owner)) {
                legacy.remove(owner)
                store.replaceLegacy(legacy)
            }
            book.remove("retireLegacy")
            store.transaction { store.write(owner, "", 0, book) }
        }
        val threads = book.getJSONObject("threads")
        val ids = threads.keys().asSequence().toList()
        val current = book.optString("active").takeIf { it in ids }
            ?: ids.maxByOrNull { threads.getJSONObject(it).optLong("updated") }
        if (current != null) {
            book.put("active", current)
            val meta = threads.getJSONObject(current)
            meta.put("messages", readPages(owner, current, meta.getInt("count")))
        }
        return book
    }

    private fun migrate(owner: String): JSONObject {
        val legacy = store.legacy()
        val record = legacy.opt(owner) ?: return empty()
        val old = when (record) {
            is JSONObject -> record
            is JSONArray -> {
                val title = (0 until record.length()).asSequence().mapNotNull { record.optJSONObject(it) }
                    .firstOrNull { it.optString("role") == "user" }?.optString("content")?.trim()?.take(56)
                empty().apply {
                    if (record.length() > 0) getJSONObject("threads").put("legacy", JSONObject()
                        .put("title", title?.ifBlank { null } ?: "New conversation")
                        .put("updated", System.currentTimeMillis()).put("messages", record))
                }
            }
            else -> error("Unknown history format")
        }
        val book = empty().put("active", old.optString("active")).put("retireLegacy", true)
        store.transaction {
            val threads = old.getJSONObject("threads")
            threads.keys().forEach { id ->
                require(id.isNotBlank())
                val thread = threads.getJSONObject(id)
                val rows = thread.getJSONArray("messages")
                val meta = JSONObject().put("title", thread.optString("title", "New conversation"))
                    .put("updated", thread.optLong("updated")).put("count", rows.length())
                book.getJSONObject("threads").put(id, meta)
                append(owner, id, 0, rows)
                check(readPages(owner, id, rows.length()).toString() == rows.toString())
            }
            store.write(owner, "", 0, book)
            check(index(owner).toString() == book.toString())
        }
        return book
    }

    fun load(owner: String, id: String): JSONArray {
        val meta = requireNotNull(index(owner)).getJSONObject("threads").getJSONObject(id)
        return readPages(owner, id, meta.getInt("count"))
    }

    private fun readPages(owner: String, id: String, count: Int): JSONArray {
        val result = JSONArray()
        for (offset in 0 until count step PAGE) {
            val page = requireNotNull(store.read(owner, id, offset / PAGE)).getJSONArray("rows")
            check(page.length() == minOf(count - offset, PAGE))
            for (i in 0 until page.length()) result.put(page.get(i))
        }
        return result
    }

    private fun append(owner: String, id: String, count: Int, extra: JSONArray) {
        var offset = 0
        while (offset < extra.length()) {
            val page = (count + offset) / PAGE
            val used = (count + offset) % PAGE
            val rows = if (used == 0) JSONArray()
                else requireNotNull(store.read(owner, id, page)).getJSONArray("rows")
            check(rows.length() == used)
            while (rows.length() < PAGE && offset < extra.length()) rows.put(extra.get(offset++))
            store.write(owner, id, page, JSONObject().put("rows", rows))
        }
    }

    fun save(owner: String, change: Change) = store.transaction {
        val book = index(owner) ?: empty()
        val threads = book.getJSONObject("threads")
        change.deleted?.let {
            require(it.isNotBlank())
            threads.remove(it)
            store.delete(owner, it)
            if (book.optString("active") == it) book.remove("active")
        }
        // A delete while saving is off must never write the replacement chat.
        if (change.id.isNotEmpty()) {
            val meta = threads.optJSONObject(change.id) ?: JSONObject().put("count", 0)
            meta.put("title", change.title).put("updated", change.updated)
            change.turn?.let {
                val extra = JSONArray(it)
                val count = meta.getInt("count")
                append(owner, change.id, count, extra)
                meta.put("count", count + extra.length())
            }
            threads.put(change.id, meta)
            if (threads.has(change.selected)) book.put("active", change.selected)
        }
        store.write(owner, "", 0, book)
    }

    companion object {
        const val PAGE = 32
        fun tail(rows: JSONArray): String {
            val turn = JSONArray()
            for (i in maxOf(0, rows.length() - 2) until rows.length()) turn.put(rows.get(i))
            return turn.toString()
        }
    }
}
