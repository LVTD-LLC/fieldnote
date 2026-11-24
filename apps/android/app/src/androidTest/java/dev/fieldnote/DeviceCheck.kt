package dev.fieldnote

import android.app.Activity
import android.app.Instrumentation
import android.os.Bundle
import android.os.SystemClock
import java.io.File

/** Exercises the bundled models on the device using an isolated library. */
class DeviceCheck : Instrumentation() {
    override fun onCreate(args: Bundle?) { super.onCreate(args); start() }
    override fun onStart() {
        val app = targetContext
        val name = "model-check-${System.nanoTime()}.db"
        val library = Library(app, name)
        val wav = File.createTempFile("speech-check", ".wav", app.cacheDir)
        val output = Bundle()
        val result = runCatching {
            context.assets.open("jfk.wav").use { input -> wav.outputStream().use { input.copyTo(it) } }
            AutomaticCaptureCheck.windows()
            AutomaticCaptureCheck.segments(app.cacheDir, library, wav)
            val start = SystemClock.elapsedRealtime()
            val model = modelFile(app, "speech.bin").path
            val text = Speech.decode(model, wav.path, "auto")!!.toString(Charsets.UTF_8).trim()
            val elapsed = SystemClock.elapsedRealtime() - start
            check("country" in text.lowercase()) { "Unexpected transcript: $text" }
            val ai = Intelligence(Encoder(app))
            AutomaticCaptureCheck.transcribeDuringCapture(app,library,ai,wav)
            fun add(text: String): Long {
                val id = library.begin(deleteAudio = false)
                library.save(id, text, ai.annotate(text))
                return id
            }
            val original = add(text)
            check(library.get(original)!!.tags.isNotEmpty())
            library.cleanUpAudio(original, wav)
            check(wav.exists())
            val ephemeral = library.begin(deleteAudio = true)
            for (state in listOf("capturing", "pending", "failed", "silent")) {
                library.change(ephemeral, state)
                library.cleanUpAudio(ephemeral, wav)
                check(wav.exists()) { "Lost original in $state" }
            }
            library.save(ephemeral, text, ai.annotate(text))
            library.cleanUpAudio(ephemeral, wav)
            check(!wav.exists() && library.get(ephemeral)!!.transcript == text)
            library.remove(ephemeral)
            context.assets.open("spanish.wav").use { input -> wav.outputStream().use { input.copyTo(it) } }
            for (language in listOf("auto", "es")) {
                val spanish = Speech.decode(model, wav.path, language)!!.toString(Charsets.UTF_8).lowercase()
                check(listOf("vamos a tomar", "quiero comprar", "salir de casa").count { it in spanish } >= 2) {
                    "Spanish transcription ($language): $spanish"
                }
            }
            val meal = add("Tomorrow I will prepare spaghetti with tomatoes and basil for dinner.")
            val flight = add("On Friday I need to book flights and a hotel for the conference in Madrid.")
            check("Tomorrow" in library.get(meal)!!.dates)
            check("Food" in library.get(meal)!!.tags) { "Unexpected tags: ${library.get(meal)!!.tags}" }
            check(library.search("What pasta was I planning to cook?", ai.encoder).first().note.id == meal)
            check(library.search("Where am I travelling?", ai.encoder).first().note.id == flight)
            check(library.search("#Food", ai.encoder).any { it.note.id == meal })
            check(library.search("#not-an-existing-tag", ai.encoder).isEmpty())
            val astronomy = add("Saturn has beautiful rings. I love observing Saturn through my telescope.")
            val specific = library.get(astronomy)!!.tags
            check(specific.any { it.contains("Saturn", true) || it.contains("telescope", true) }) { "Unexpected topics: $specific" }
            val q = "In which city is the conference?"
            val answer = ai.encoder.answer(q, library.search(q, ai.encoder))
            check(answer?.quote?.contains("Madrid",true) == true) { "Unexpected answer: $answer" }
            output.putString("stream","\nPASS. Whisper ${elapsed}ms. ${text}\nSpanish auto-detection and explicit Spanish, schedule boundaries, exact minute rollover, partial segments, automatic audio cleanup, topic tags ($specific), tag filters, semantic retrieval and question answering passed.\n")
        }
        library.close(); app.deleteDatabase(name); wav.delete()
        result.exceptionOrNull()?.let { output.putString("stream","\nFAIL. "+it.stackTraceToString()) }
        finish(if(result.isSuccess) Activity.RESULT_OK else Activity.RESULT_CANCELED, output)
    }
}
