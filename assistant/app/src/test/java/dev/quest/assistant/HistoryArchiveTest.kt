package dev.quest.assistant

import dev.quest.assistant.HistoryArchive.Change
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class HistoryArchiveTest {
    private data class Key(val owner: String, val thread: String, val page: Int)

    /** Separate JSON snapshots, like the database. A rollback restores pages and index together. */
    private class Memory : HistoryArchive.Records {
        var old = JSONObject()
        val data = mutableMapOf<Key, String>()
        val reads = mutableListOf<Key>()
        val writes = mutableListOf<Key>()
        var interrupt: Key? = null
        var corrupt: Key? = null
        var stopBeforeCleanup = false
        private var editing = false

        override fun legacy() = JSONObject(old.toString())
        override fun replaceLegacy(value: JSONObject) {
            check(!editing)
            check(!stopBeforeCleanup)
            old = JSONObject(value.toString())
        }

        override fun transaction(block: () -> Unit) {
            check(!editing)
            val committed = data.toMap()
            editing = true
            try {
                block()
            } catch (failure: Throwable) {
                data.clear()
                data.putAll(committed)
                throw failure
            } finally {
                editing = false
            }
        }

        override fun read(owner: String, thread: String, page: Int): JSONObject? {
            val key = Key(owner, thread, page)
            reads.add(key)
            return data[key]?.let { JSONObject(it) }
        }

        override fun write(owner: String, thread: String, page: Int, value: JSONObject) {
            check(editing)
            val key = Key(owner, thread, page)
            writes.add(key)
            check(interrupt != key)
            data[key] = if (corrupt == key) JSONObject().put("rows", JSONArray()).toString() else value.toString()
        }

        override fun delete(owner: String, thread: String) {
            check(editing && thread.isNotBlank())
            data.keys.removeAll { it.owner == owner && it.thread == thread }
        }
    }

    private val store = Memory()
    private val archive = HistoryArchive(store)
    private val page = HistoryArchive.PAGE
    private fun rows(count: Int, start: Int = 0) = JSONArray().apply {
        repeat(count) {
            val index = start + it
            put(JSONObject().put("role", if (index % 2 == 0) "user" else "assistant")
                .put("content", "Message $index 🎧").put("avatar", "Chat").put("extra", index))
        }
    }
    private fun thread(title: String, updated: Long, messages: JSONArray) =
        JSONObject().put("title", title).put("updated", updated).put("messages", messages)
    private fun legacyBook(active: String = "a") = JSONObject().put("active", active)
        .put("threads", JSONObject()
            .put("a", thread("Original title", 8L, rows(page + 1)))
            .put("b", thread("Second", 12L, rows(page * 2, 100)))
            .put("c", thread("Empty", 10L, rows(0))))

    private fun assertMessages(expected: JSONArray, actual: JSONArray) =
        assertEquals(expected.toString(), actual.toString())

    @Test fun migrateFlatHistoryPreservesRowsAndUsesFirstUserTitle() {
        val original = rows(page * 2 + 1, 1)
        val title = "An unusually long prompt about a headset".repeat(3)
        original.getJSONObject(1).put("content", "    $title    ")
        store.old.put("one", original).put("two", rows(2))
        val book = archive.open("one")
        assertEquals("legacy", book.getString("active"))
        val thread = book.getJSONObject("threads").getJSONObject("legacy")
        assertEquals(title.take(56), thread.getString("title"))
        assertEquals(original.length(), thread.getInt("count"))
        assertMessages(original, thread.getJSONArray("messages"))
        assertFalse(store.old.has("one"))
        assertMessages(rows(2), store.old.getJSONArray("two"))
        assertMessages(original, HistoryArchive(store).load("one", "legacy"))
        assertFalse(store.read("one", "", 0)!!.toString().contains("messages"))
    }

    @Test fun migrateNamedThreadsPreservesSelectionAndReadsOnlyTheSelectedPagesOnReopen() {
        store.old.put("me", legacyBook())
        archive.open("me")
        store.reads.clear()
        val book = HistoryArchive(store).open("me")
        assertEquals("a", book.getString("active"))
        val threads = book.getJSONObject("threads")
        assertEquals(3, threads.length())
        assertEquals("Original title", threads.getJSONObject("a").getString("title"))
        assertEquals(8L, threads.getJSONObject("a").getLong("updated"))
        assertMessages(rows(page + 1), threads.getJSONObject("a").getJSONArray("messages"))
        assertFalse(threads.getJSONObject("b").has("messages"))
        assertEquals(listOf(Key("me", "a", 0), Key("me", "a", 1)), store.reads.filter { it.thread.isNotEmpty() })
        store.reads.clear()
        assertMessages(rows(page * 2, 100), archive.load("me", "b"))
        assertMessages(rows(0), archive.load("me", "c"))
        assertEquals(listOf(Key("me", "b", 0), Key("me", "b", 1)), store.reads.filter { it.thread.isNotEmpty() })
    }

    @Test fun missingSelectionFallsBackToNewestChatAndEmptyHistoryCreatesNoPhantomChat() {
        store.old.put("me", legacyBook("gone")).put("empty", JSONArray())
        assertEquals("b", archive.open("me").getString("active"))
        for (owner in listOf("empty", "missing")) {
            val book = archive.open(owner)
            assertEquals(0, book.getJSONObject("threads").length())
            assertTrue(book.optString("active").isBlank())
        }
    }

    @Test fun failedMigrationDoesNotRetireLegacyOrCommitPartialPages() {
        for (failure in listOf("page", "index", "corruption")) {
            val records = Memory()
            records.old.put("me", legacyBook())
            val original = records.old.toString()
            when (failure) {
                "page" -> records.interrupt = Key("me", "a", 1)
                "index" -> records.interrupt = Key("me", "", 0)
                else -> records.corrupt = Key("me", "a", 0)
            }
            assertTrue(runCatching { HistoryArchive(records).open("me") }.isFailure)
            assertEquals(original, records.old.toString())
            assertTrue(records.data.isEmpty())
            records.interrupt = null
            records.corrupt = null
            val retried = HistoryArchive(records)
            retried.open("me")
            assertMessages(rows(page + 1), retried.load("me", "a"))
            assertFalse(records.old.has("me"))
        }
    }

    @Test fun interruptionAfterCommitNeverDuplicatesOrReplaysLegacy() {
        store.old.put("me", rows(page))
        store.stopBeforeCleanup = true
        runCatching { archive.open("me") }
        assertTrue(store.old.has("me"))
        assertTrue(store.data.containsKey(Key("me", "", 0)))
        store.stopBeforeCleanup = false
        val recovered = HistoryArchive(store)
        recovered.open("me")
        assertFalse("Reopening must retire the stale legacy snapshot", store.old.has("me"))
        recovered.save("me", Change("legacy", "New title", 1, "legacy", rows(2, page).toString()))
        assertMessages(rows(page + 2), recovered.load("me", "legacy"))
        assertEquals("New title", HistoryArchive(store).open("me").getJSONObject("threads")
            .getJSONObject("legacy").getString("title"))
    }

    @Test fun unknownOrMalformedLegacyIsPreserved() {
        for (bad in listOf("unknown", JSONObject().put("threads", JSONObject().put("bad", JSONObject())))) {
            store.old.put("me", bad)
            val original = store.old.toString()
            assertTrue(runCatching { archive.open("me") }.isFailure)
            assertEquals(original, store.old.toString())
            assertTrue(store.data.isEmpty())
        }
    }

    @Test fun appendAcrossPageBoundariesTouchesOnlyTheTail() {
        for (count in listOf(0, 1, page - 1, page, page + 1, page * 2 - 1, page * 2)) {
            val owner = "account$count"
            archive.save(owner, Change("a", "First", 1, "a", rows(count).toString()))
            store.writes.clear()
            store.reads.clear()
            archive.save(owner, Change("a", "Second", 2, "a", rows(2, count).toString()))
            val pages = (count / page..(count + 1) / page).map { Key(owner, "a", it) }
            assertEquals(pages, store.writes.filter { it.thread.isNotEmpty() })
            assertEquals(if (count % page == 0) emptyList() else pages.take(1),
                store.reads.filter { it.thread.isNotEmpty() })
            assertMessages(rows(count + 2), archive.load(owner, "a"))
        }
    }

    @Test fun writeFailureRollsBackBothPartialPageAndSelectionIncludingDelete() {
        archive.save("me", Change("a", "First", 1, "a", rows(page - 1).toString()))
        archive.save("me", Change("b", "Second", 2, "b", rows(2).toString()))
        val committed = store.data.toMap()
        val update = Change("a", "Renamed", 3, "a", rows(2, page - 1).toString(), deleted = "b")
        for (key in listOf(Key("me", "a", 1), Key("me", "", 0))) {
            store.interrupt = key
            assertTrue(runCatching { archive.save("me", update) }.isFailure)
            assertEquals(committed, store.data)
            assertEquals("b", archive.open("me").getString("active"))
        }
        store.interrupt = null
        archive.save("me", update)
        assertMessages(rows(page + 1), archive.load("me", "a"))
        assertEquals("a", archive.open("me").getString("active"))
        assertFalse(store.data.keys.any { it.thread == "b" })
    }

    @Test fun deletionWithRetentionOffNeverWritesReplacementChatOrTemporaryTurn() {
        archive.save("me", Change("a", "Saved", 1, "a", rows(page + 2).toString()))
        archive.save("me", Change("", "Private title", 2, "temporary", rows(2, 3000).toString(), deleted = "a"))
        assertTrue(store.data.keys.none { it.thread.isNotEmpty() })
        assertEquals(0, archive.open("me").getJSONObject("threads").length())
        assertFalse(store.data.values.any { "Private title" in it || "temporary" in it || "3000" in it })
    }

    @Test fun resumingRetentionAppendsOnlyTheNewTurnEvenWithTemporaryMessagesInMemory() {
        archive.save("me", Change("a", "Saved", 1, "a", rows(2).toString()))
        val visible = rows(2).put("temporary question").put("temporary reply")
        visible.put(rows(2, 2).get(0)).put(rows(2, 2).get(1))
        archive.save("me", Change("a", "Saved", 2, "a", HistoryArchive.tail(visible)))
        assertMessages(rows(4), archive.load("me", "a"))
        assertFalse(store.data.values.any { "temporary" in it })
    }

    @Test fun rapidQueuedTurnsRemainImmutableAndAccountsWithMatchingIdsStaySeparate() {
        val live = JSONArray()
        val changes = List(120) { i ->
            val pair = rows(2, i * 2)
            live.put(pair.get(0)).put(pair.get(1))
            Change("same", "Turn $i", i.toLong(), "same", HistoryArchive.tail(live))
        }
        live.getJSONObject(0).put("content", "changed after queueing")
        archive.save("other", Change("same", "Independent", 10, "same", rows(2, 3000).toString()))
        changes.forEach { archive.save("me", it) }
        assertMessages(rows(240), archive.load("me", "same"))
        val book = archive.open("me")
        assertEquals("Turn 119", book.getJSONObject("threads").getJSONObject("same").getString("title"))
        archive.save("me", Change("next", "New", 200, "next", deleted = "same"))
        assertFalse(archive.open("me").getJSONObject("threads").has("same"))
        assertMessages(rows(2, 3000), archive.load("other", "same"))
    }

    @Test fun renameDoesNotReadOrRewriteMessagesOrChangeTheCurrentSelection() {
        store.old.put("me", legacyBook())
        archive.open("me")
        store.reads.clear()
        store.writes.clear()
        archive.save("me", Change("b", "Renamed", 99, "a"))
        assertTrue((store.reads + store.writes).all { it.thread == "" })
        val opened = archive.open("me")
        assertEquals("a", opened.getString("active"))
        assertEquals("Renamed", opened.getJSONObject("threads").getJSONObject("b").getString("title"))
        assertMessages(rows(page * 2, 100), archive.load("me", "b"))
    }
}
