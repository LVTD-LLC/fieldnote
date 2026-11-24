package dev.fieldnote

import android.content.*
import android.database.Cursor
import android.net.Uri
import android.os.*
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject

class AgentProvider : ContentProvider() {
    override fun onCreate() = true
    override fun call(method: String, arg: String?, extras: Bundle?): Bundle {
        val context = requireNotNull(context)
        check(Binder.getCallingUid() == 2000) { "Requires an authorized ADB shell." }
        check(context.getSharedPreferences("access", Context.MODE_PRIVATE).getBoolean("agent",false)) {
            "Enable agent access in Fieldnote's menu first."
        }
        require(method == "search" && arg != null && arg.length < 4096)
        val query = Base64.decode(arg, Base64.URL_SAFE).toString(Charsets.UTF_8)
        val book = context.applicationContext as Notebook
        val items = JSONArray()
        book.library.search(query, book.intelligence.encoder).forEach { hit ->
            items.put(JSONObject().apply {
                put("id", hit.note.id); put("createdAt", java.time.Instant.ofEpochMilli(hit.note.created).toString())
                put("title", hit.note.title); put("excerpt", hit.excerpt)
                put("tags", JSONArray(hit.note.tags)); put("dates", JSONArray(hit.note.dates))
            })
        }
        return Bundle().apply { putString("data", Base64.encodeToString(items.toString().toByteArray(), Base64.NO_WRAP)) }
    }
    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, args: Array<out String>?, sort: String?): Cursor? = throw UnsupportedOperationException()
    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = throw UnsupportedOperationException()
    override fun delete(uri: Uri, selection: String?, args: Array<out String>?): Int = throw UnsupportedOperationException()
    override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<out String>?): Int = throw UnsupportedOperationException()
}
