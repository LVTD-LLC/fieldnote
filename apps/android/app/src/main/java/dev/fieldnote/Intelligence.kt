package dev.fieldnote

import android.content.Context
import java.io.File

object Speech {
    init { System.loadLibrary("fieldnote") }
    external fun decode(model: String, recording: String, language: String): ByteArray?

    // Language tokens in the multilingual Whisper base vocabulary.
    val languages = """en zh de es ru ko fr ja pt tr pl ca nl ar sv it id hi fi vi he uk el ms cs ro da hu ta no th ur hr bg lt la mi ml cy sk te fa lv bn sr az sl kn et mk br eu is hy ne mn bs kk sq sw gl mr pa si km sn yo so af oc ka be tg sd gu am yi lo uz fo ht ps tk nn mt sa lb my bo tl mg as tt haw ln ha ba jw su""".split(" ")

    fun language(context: Context): String =
        context.getSharedPreferences("recordings", Context.MODE_PRIVATE).getString("spokenLanguage", "auto")
            ?.takeIf { it in languages } ?: "auto"

    fun setLanguage(context: Context, code: String) {
        require(code == "auto" || code in languages)
        context.getSharedPreferences("recordings", Context.MODE_PRIVATE).edit().putString("spokenLanguage", code).apply()
    }
}

// Use versioned file names so an app upgrade can introduce new weights safely.
@Synchronized
fun modelFile(context: Context, asset: String): File {
    val dir = File(context.noBackupFilesDir, "models-v1").apply { mkdirs() }
    val file = File(dir, if (asset == "speech.bin") "whisper-base-multi-q5_1.bin" else asset)
    if (!file.exists()) {
        val tmp = File(dir, "${file.name}.part")
        context.assets.open("models/$asset").use { input -> tmp.outputStream().use { input.copyTo(it) } }
        check(tmp.renameTo(file)) { "Could not prepare the model." }
    }
    if (asset == "speech.bin") File(dir, "speech.bin").delete() // Retire the previous English-only weights.
    return file
}

data class Passage(val text: String, val vector: FloatArray)
data class Annotation(val title: String, val tags: List<String>, val dates: List<String>, val passages: List<Passage>)
fun similarity(a: FloatArray, b: FloatArray): Float {
    var score = 0f
    for (i in a.indices) score += a[i] * b[i]
    return score
}

class Intelligence(val encoder: Encoder) {
    companion object { const val TAG_VERSION = 1 }
    private val topics = TopicTags(encoder)
    private val categories by lazy {
        mapOf(
            "Idea" to "a new idea, invention, brainstorm or creative possibility",
            "To-do" to "an action item, task or reminder of something I need to do",
            "Decision" to "a choice or decision made between alternatives",
            "Work" to "work, projects, clients, product development or team meetings",
            "Travel" to "travel plans, flights, hotels or places to visit",
            "Food" to "cooking a meal, recipes, ingredients or restaurants",
            "People" to "family, friends, relationships or social plans",
            "Health" to "health, sleep, exercise, fitness or training",
            "Learning" to "learning, reading a book, studying or researching"
        ).mapValues { encoder.embed(it.value) }
    }
    private val datePattern = Regex("""\b(?:day after tomorrow|today|tomorrow|yesterday|(?:next |this |last )?(?:Monday|Tuesday|Wednesday|Thursday|Friday|Saturday|Sunday|week|month|weekend)|(?:Jan(?:uary)?|Feb(?:ruary)?|March|April|May|June|July|Aug(?:ust)?|Sept?(?:ember)?|Oct(?:ober)?|Nov(?:ember)?|Dec(?:ember)?)\s+\d{1,2}(?:st|nd|rd|th)?(?:,?\s+\d{4})?|\d{4}-\d{2}-\d{2})\b""", RegexOption.IGNORE_CASE)
    fun transcribe(context: Context, library: Library, id: Long, file: File) {
        val bytes = Speech.decode(modelFile(context, "speech.bin").path, file.path, Speech.language(context))
            ?: error("Speech decoder failed")
        val text = bytes.toString(Charsets.UTF_8).trim()
        if (text.isBlank()) {
            library.change(id, "silent")
            library.discardSilentSegment(id, file)
        } else {
            library.save(id, text, annotate(text))
            library.cleanUpAudio(id, file)
        }
    }

    fun annotate(text: String): Annotation {
        val sentences = text.split(Regex("""(?<=[.!?])\s+|\n+""")).filter { it.isNotBlank() }
        val passages = sentences.flatMap { sentence ->
            sentence.split(Regex("\\s+")).chunked(65).map { it.joinToString(" ") }
        }.map { Passage(it, encoder.embed(it)) }
        val categoriesForNote = categories.mapValues { (_, vector) -> passages.maxOf { similarity(it.vector, vector) } }
            .filterValues { it >= .24f }.entries.sortedByDescending { it.value }.take(2).map { it.key }
        val tags = (categoriesForNote + topics.select(text, passages)).distinctBy { it.lowercase() }.ifEmpty { listOf("Voice note") }
        val title = sentences.first().split(Regex("\\s+")).let { words ->
            words.take(9).joinToString(" ").trimEnd('.', ',', ':') + if (words.size > 9) "…" else ""
        }
        return Annotation(title, tags, datePattern.findAll(text).map { it.value }.distinctBy { it.lowercase() }.toList(), passages)
    }
}
