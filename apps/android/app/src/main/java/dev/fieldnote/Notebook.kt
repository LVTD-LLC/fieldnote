package dev.fieldnote

import android.app.Application
import android.os.Handler
import android.os.Looper
import android.util.Log
import java.io.File
import java.util.concurrent.Executors

class Notebook : Application() {
    val library by lazy { Library(this) }
    val intelligence by lazy { Intelligence(Encoder(this)) }
    val analysis = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    val listeners = mutableSetOf<() -> Unit>()
    @Volatile var active: Long? = null
    @Volatile var starting = false
    @Volatile var peak = 0f
    var captureError: String? = null
    private val recordingPrefs by lazy { getSharedPreferences("recordings", MODE_PRIVATE) }
    var autoDeleteAudio: Boolean
        get() = recordingPrefs.getBoolean("delete_after_transcription", true)
        set(value) { recordingPrefs.edit().putBoolean("delete_after_transcription", value).apply() }

    fun audio(id: Long) = File(filesDir, "audio/$id.wav").also { it.parentFile?.mkdirs() }
    fun refresh() { main.post { listeners.toList().forEach { it() } } }
    override fun onCreate() {
        super.onCreate()
        CaptureWidget.refresh(this)
        // Snapshot interrupted entries before the activity or a restarted service can begin a new one.
        val notes = library.all()
        for (note in notes) {
            if (note.state == "capturing") {
                val file = audio(note.id)
                if (file.length() <= 44) { library.remove(note.id); file.delete(); continue }
                Wav.finish(file)
                library.change(note.id, "pending", (file.length() - 44) / 32)
            }
            if (note.state in setOf("capturing", "pending")) process(note.id)
        }
        // Restore retention and tags after an interrupted save or an app upgrade.
        analysis.execute {
            for (note in notes.filter { it.state == "ready" }) {
                if (note.deleteAudio) library.cleanUpAudio(note.id, audio(note.id))
                if (note.tagVersion < Intelligence.TAG_VERSION) {
                    try {
                        library.updateTags(note.id, intelligence.annotate(note.transcript).tags)
                        refresh()
                    } catch (e: Exception) {
                        Log.e("Fieldnote", "Could not refresh tags for note ${note.id}", e)
                    }
                }
            }
        }
    }
    fun process(id: Long) {
        analysis.execute {
            try {
                val file = audio(id)
                val bytes = Speech.decode(modelFile(this, "speech.bin").path, file.path)
                    ?: error("Speech decoder failed")
                val text = bytes.toString(Charsets.UTF_8).trim()
                if (text.isBlank()) library.change(id, "silent")
                else {
                    library.save(id, text, intelligence.annotate(text))
                    library.cleanUpAudio(id, file)
                }
            } catch (e: Exception) {
                Log.e("Fieldnote", "Could not process note $id", e)
                library.change(id, "failed")
            } finally { refresh() }
        }
    }
}
