package dev.quest.assistant

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import org.json.JSONObject
import java.security.MessageDigest

/** Private database. Titles, timestamps, account names, selection and messages stay encrypted.
 * Split ciphertext below CursorWindow limits even for unusually large imported replies. */
internal class HistoryDatabase(context: Context) :
    SQLiteOpenHelper(context, "history-v2.db", null, 1), HistoryArchive.Records {
    private val cipherStore = ProtectedStore(context, "quest_assistant_history_v1", "history")
    override fun legacy() = cipherStore.read()
    override fun replaceLegacy(value: JSONObject) = cipherStore.write(value)
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE records (owner TEXT, chat TEXT, page INTEGER, part INTEGER, data TEXT," +
            " PRIMARY KEY(owner,chat,page,part))")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) =
        error("Unsupported history version")

    override fun transaction(block: () -> Unit) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            block()
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
    }

    private fun digest(value: String) = android.util.Base64.encodeToString(
        MessageDigest.getInstance("SHA-256").digest(value.toByteArray()), android.util.Base64.NO_WRAP)

    override fun read(owner: String, thread: String, page: Int): JSONObject? {
        val key = digest(owner)
        val chat = digest(thread)
        val data = StringBuilder()
        writableDatabase.rawQuery("SELECT data FROM records WHERE owner=? AND chat=? AND page=? ORDER BY part",
            arrayOf(key, chat, page.toString())).use {
            while (it.moveToNext()) data.append(it.getString(0))
        }
        if (data.isEmpty()) return null
        return cipherStore.decode(data.toString(), "$key:$chat:$page")
    }

    override fun write(owner: String, thread: String, page: Int, value: JSONObject) {
        val key = digest(owner)
        val chat = digest(thread)
        val encoded = cipherStore.encode(value, "$key:$chat:$page")
        val db = writableDatabase
        check(db.inTransaction())
        db.delete("records", "owner=? AND chat=? AND page=?", arrayOf(key, chat, page.toString()))
        encoded.chunked(256 * 1024).forEachIndexed { part, data ->
            db.execSQL("INSERT INTO records VALUES (?,?,?,?,?)", arrayOf(key, chat, page, part, data))
        }
    }

    override fun delete(owner: String, thread: String) {
        writableDatabase.delete("records", "owner=? AND chat=?", arrayOf(digest(owner), digest(thread)))
    }
}
