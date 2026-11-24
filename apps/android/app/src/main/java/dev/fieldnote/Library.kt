package dev.fieldnote

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import org.json.JSONArray
import java.nio.ByteBuffer

data class Note(val id: Long, val created: Long, val duration: Long, val state: String,
                val title: String, val transcript: String, val tags: List<String>, val dates: List<String>)
data class Match(val note: Note, val excerpt: String, val score: Float)

class Library(context: Context, name: String = "fieldnote.sqlite") : SQLiteOpenHelper(context, name, null, 1) {
    override fun onConfigure(db: SQLiteDatabase) { db.setForeignKeyConstraintsEnabled(true) }
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("""CREATE TABLE notes(id INTEGER PRIMARY KEY AUTOINCREMENT, created INTEGER NOT NULL,
            duration INTEGER NOT NULL DEFAULT 0, state TEXT NOT NULL, title TEXT NOT NULL DEFAULT '',
            transcript TEXT NOT NULL DEFAULT '', tags TEXT NOT NULL DEFAULT '[]', dates TEXT NOT NULL DEFAULT '[]')""")
        db.execSQL("""CREATE TABLE passages(note INTEGER NOT NULL REFERENCES notes(id) ON DELETE CASCADE,
            text TEXT NOT NULL, vector BLOB NOT NULL)""")
        db.execSQL("CREATE INDEX passage_note ON passages(note)")
    }
    override fun onUpgrade(db: SQLiteDatabase, old: Int, new: Int) = error("Unknown schema version $new")
    fun begin(): Long = writableDatabase.insertOrThrow("notes", null, ContentValues().apply {
        put("created", System.currentTimeMillis()); put("state", "capturing")
    })
    fun change(id: Long, state: String, duration: Long? = null) {
        writableDatabase.update("notes", ContentValues().apply {
            put("state", state); if (duration != null) put("duration", duration)
        }, "id=?", arrayOf(id.toString()))
    }
    private fun strings(raw: String) = JSONArray(raw).let { a -> List(a.length()) { a.getString(it) } }
    private fun note(c: Cursor) = Note(c.getLong(0), c.getLong(1), c.getLong(2), c.getString(3),
        c.getString(4), c.getString(5), strings(c.getString(6)), strings(c.getString(7)))
    fun all(): List<Note> = readableDatabase.rawQuery("SELECT * FROM notes ORDER BY created DESC", null).use { c ->
        buildList { while (c.moveToNext()) add(note(c)) }
    }
    fun get(id: Long): Note? = readableDatabase.rawQuery("SELECT * FROM notes WHERE id=?", arrayOf(id.toString())).use {
        if (it.moveToFirst()) note(it) else null
    }
    fun save(id: Long, text: String, info: Annotation) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            db.update("notes", ContentValues().apply {
                put("state", "ready"); put("transcript", text); put("title", info.title)
                put("tags", JSONArray(info.tags).toString()); put("dates", JSONArray(info.dates).toString())
            }, "id=?", arrayOf(id.toString()))
            db.delete("passages", "note=?", arrayOf(id.toString()))
            for (part in info.passages) {
                val bytes = ByteBuffer.allocate(part.vector.size * 4)
                bytes.asFloatBuffer().put(part.vector)
                db.insertOrThrow("passages", null, ContentValues().apply {
                    put("note", id); put("text", part.text); put("vector", bytes.array())
                })
            }
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
    }
    fun remove(id: Long) { writableDatabase.delete("notes", "id=?", arrayOf(id.toString())) }
    fun search(query: String, encoder: Encoder): List<Match> {
        if (query.isBlank()) return emptyList()
        val needle = query.trim().take(500)
        val queryVector = encoder.embed(needle)
        val best = mutableMapOf<Long, Pair<String, Float>>()
        readableDatabase.rawQuery("SELECT note,text,vector FROM passages", null).use { c ->
            while (c.moveToNext()) {
                val id = c.getLong(0)
                val text = c.getString(1)
                val vector = FloatArray(queryVector.size)
                ByteBuffer.wrap(c.getBlob(2)).asFloatBuffer().get(vector)
                val score = similarity(queryVector, vector) + if (text.contains(needle, true)) .45f else 0f
                if (score >= .27f && score > (best[id]?.second ?: -1f)) best[id] = text to score
            }
        }
        return best.entries.sortedByDescending { it.value.second }.take(8).mapNotNull { (id, hit) ->
            get(id)?.let { Match(it, hit.first, hit.second) }
        }
    }
}
