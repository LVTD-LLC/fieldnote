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
    var sessionStartedAt = 0L
    var automaticSession = false
    var armed = false
    val planPrefs by lazy { getSharedPreferences("recording_plan", MODE_PRIVATE) }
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
        val notes = library.needingRecovery()
        for (note in notes) {
            if (note.automatic && note.state == "silent") library.discardSilentSegment(note.id, audio(note.id))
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
            File(filesDir,"audio").listFiles()?.forEach { file ->
                file.nameWithoutExtension.toLongOrNull()?.let { id -> library.cleanUpAudio(id, file) }
            }
            for (note in notes.filter { it.state == "ready" }) {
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
                intelligence.transcribe(this, library, id, audio(id))
            } catch (e: Exception) {
                Log.e("Fieldnote", "Could not process note $id", e)
                library.change(id, "failed")
            } finally { refresh() }
        }
    }
}
