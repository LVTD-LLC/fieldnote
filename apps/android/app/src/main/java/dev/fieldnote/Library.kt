package dev.fieldnote

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import org.json.JSONArray
import java.nio.ByteBuffer
import java.io.File
import android.util.Log

data class Note(val id: Long, val created: Long, val duration: Long, val state: String,
                val title: String, val transcript: String, val tags: List<String>, val dates: List<String>,
                val deleteAudio: Boolean, val tagVersion: Int, val automatic: Boolean)
data class Match(val note: Note, val excerpt: String, val score: Float)

class Library(context: Context, name: String = "fieldnote.sqlite") : SQLiteOpenHelper(context, name, null, 3) {
    override fun onConfigure(db: SQLiteDatabase) { db.setForeignKeyConstraintsEnabled(true) }
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("""CREATE TABLE notes(id INTEGER PRIMARY KEY AUTOINCREMENT, created INTEGER NOT NULL,
            duration INTEGER NOT NULL DEFAULT 0, state TEXT NOT NULL, title TEXT NOT NULL DEFAULT '',
            transcript TEXT NOT NULL DEFAULT '', tags TEXT NOT NULL DEFAULT '[]', dates TEXT NOT NULL DEFAULT '[]',
            delete_audio INTEGER NOT NULL DEFAULT 0, tag_version INTEGER NOT NULL DEFAULT 0, automatic INTEGER NOT NULL DEFAULT 0)""")
        db.execSQL("""CREATE TABLE passages(note INTEGER NOT NULL REFERENCES notes(id) ON DELETE CASCADE,
            text TEXT NOT NULL, vector BLOB NOT NULL)""")
        db.execSQL("CREATE INDEX passage_note ON passages(note)")
    }
    override fun onUpgrade(db: SQLiteDatabase, old: Int, new: Int) {
        require(old in 1..2 && new == 3)
        if (old == 1) {
            db.execSQL("ALTER TABLE notes ADD COLUMN delete_audio INTEGER NOT NULL DEFAULT 0")
            db.execSQL("ALTER TABLE notes ADD COLUMN tag_version INTEGER NOT NULL DEFAULT 0")
        }
        db.execSQL("ALTER TABLE notes ADD COLUMN automatic INTEGER NOT NULL DEFAULT 0")
    }
    fun begin(deleteAudio: Boolean, automatic: Boolean = false): Long = writableDatabase.insertOrThrow("notes", null, ContentValues().apply {
        put("automatic", automatic)
        put("created", System.currentTimeMillis()); put("state", "capturing"); put("delete_audio", deleteAudio)
    })
    fun change(id: Long, state: String, duration: Long? = null) {
        writableDatabase.update("notes", ContentValues().apply {
            put("state", state); if (duration != null) put("duration", duration)
        }, "id=?", arrayOf(id.toString()))
    }
    private fun strings(raw: String) = JSONArray(raw).let { a -> List(a.length()) { a.getString(it) } }
    private fun note(c: Cursor) = Note(c.getLong(0), c.getLong(1), c.getLong(2), c.getString(3),
        c.getString(4), c.getString(5), strings(c.getString(6)), strings(c.getString(7)), c.getInt(8) != 0, c.getInt(9), c.getInt(10) != 0)
    data class IndexEntry(val id: Long, val tags: List<String>)
    fun index(): List<IndexEntry> = readableDatabase.rawQuery(
        "SELECT id,tags FROM notes WHERE state!='capturing' ORDER BY created DESC,id DESC", null
    ).use { c -> buildList { while (c.moveToNext()) add(IndexEntry(c.getLong(0),strings(c.getString(1)))) } }

    fun page(ids: List<Long>): List<Note> = ids.chunked(400).flatMap { batch ->
        val placeholders = batch.joinToString(",") { "?" }
        readableDatabase.rawQuery("SELECT * FROM notes WHERE id IN ($placeholders) ORDER BY created DESC,id DESC",
            batch.map { it.toString() }.toTypedArray()).use { c -> buildList { while (c.moveToNext()) add(note(c)) } }
    }

    fun needingRecovery(): List<Note> = readableDatabase.rawQuery(
        """SELECT * FROM notes WHERE state IN ('capturing','pending') OR (automatic=1 AND state='silent')
           OR (state='ready' AND tag_version < ?) ORDER BY created""", arrayOf(Intelligence.TAG_VERSION.toString())
    ).use { c -> buildList { while (c.moveToNext()) add(note(c)) } }

    fun get(id: Long): Note? = readableDatabase.rawQuery("SELECT * FROM notes WHERE id=?", arrayOf(id.toString())).use {
        if (it.moveToFirst()) note(it) else null
    }
    fun save(id: Long, text: String, info: Annotation) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            db.update("notes", ContentValues().apply {
                put("tag_version", Intelligence.TAG_VERSION); put("state", "ready"); put("transcript", text); put("title", info.title)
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
    fun updateTags(id: Long, tags: List<String>) {
        writableDatabase.update("notes", ContentValues().apply {
            put("tags", JSONArray(tags).toString())
            put("tag_version", Intelligence.TAG_VERSION)
        }, "id=? AND state='ready'", arrayOf(id.toString()))
    }

    fun cleanUpAudio(id: Long, file: File) {
        try {
            if (!file.exists()) return
            val note = get(id) ?: return
            if (note.deleteAudio && note.state == "ready" && note.transcript.isNotBlank() && !file.delete()) {
                Log.w("Fieldnote", "Will retry recording cleanup for note $id on next launch")
            }
        } catch (e: RuntimeException) {
            // A cleanup failure must never put an already committed transcript into the failed state.
            Log.w("Fieldnote", "Could not clean up audio for note $id", e)
        }
    }

    fun discardSilentSegment(id: Long, file: File) {
        // The durable silent state lets startup retry an interrupted unlink before dropping the row.
        val note = get(id) ?: return
        if (note.automatic && note.state == "silent" && (!file.exists() || file.delete())) remove(id)
    }

    fun remove(id: Long) { writableDatabase.delete("notes", "id=?", arrayOf(id.toString())) }
    fun search(query: String, encoder: Encoder): List<Match> {
        if (query.isBlank()) return emptyList()
        val tagOnly = query.trimStart().startsWith("#")
        val needle = query.trim().removePrefix("#").trim().take(500)
        if (needle.isEmpty()) return emptyList()
        val tagged = mutableSetOf<Long>()
        readableDatabase.rawQuery("SELECT id,tags FROM notes WHERE state='ready'", null).use { cursor ->
            while (cursor.moveToNext()) {
                if (strings(cursor.getString(1)).any { it.equals(needle, true) }) tagged += cursor.getLong(0)
            }
        }
        if (tagOnly && tagged.isEmpty()) return emptyList()
        val queryVector = encoder.embed(needle)
        val best = mutableMapOf<Long, Pair<String, Float>>()
        readableDatabase.rawQuery("SELECT note,text,vector FROM passages", null).use { c ->
            while (c.moveToNext()) {
                val id = c.getLong(0)
                if (tagOnly && id !in tagged) continue
                val text = c.getString(1)
                val vector = FloatArray(queryVector.size)
                ByteBuffer.wrap(c.getBlob(2)).asFloatBuffer().get(vector)
                val literalBoost = if (text.contains(needle, true)) .45f else 0f
                val score = similarity(queryVector, vector) + literalBoost + if (id in tagged) 1.25f else 0f
                if (score >= .27f && score > (best[id]?.second ?: -1f)) best[id] = text to score
            }
        }
        return best.entries.sortedByDescending { it.value.second }.take(8).mapNotNull { (id, hit) ->
            get(id)?.let { Match(it, hit.first, hit.second) }
        }
    }
}
