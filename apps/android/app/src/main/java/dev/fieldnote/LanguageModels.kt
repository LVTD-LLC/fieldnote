package dev.fieldnote

import ai.onnxruntime.*
import android.content.Context
import java.nio.LongBuffer
import java.text.Normalizer
import java.util.Locale
import kotlin.math.sqrt

private data class Piece(val id: Long, val first: Int, val last: Int)

private class WordPiece(context: Context) {
    private val vocab = context.assets.open("models/vocab.txt").bufferedReader().use { reader ->
        reader.readLines().mapIndexed { i, token -> token to i.toLong() }.toMap()
    }
    private val words = Regex("""[\p{L}\p{M}\p{N}]+|[^\p{L}\p{M}\p{N}\s]""")
    private val accents = Regex("\\p{M}+")
    fun tokenize(text: String, limit: Int): List<Piece> {
        val tokens = mutableListOf<Piece>()
        for (match in words.findAll(text)) {
            val word = Normalizer.normalize(match.value.lowercase(Locale.ROOT), Normalizer.Form.NFD).replace(accents, "")
            val parts = mutableListOf<Piece>()
            var start = 0
            while (start < word.length && word.length <= 100) {
                var end = word.length
                var id: Long? = null
                while (end > start) {
                    id = vocab[(if (start == 0) "" else "##") + word.substring(start, end)]
                    if (id != null) break
                    end--
                }
                if (id == null) break
                // Keep original word boundaries for readable answer spans, including accents.
                parts += Piece(id,match.range.first,match.range.last)
                start = end
            }
            if (start == word.length) tokens.addAll(parts) else tokens += Piece(100L,match.range.first,match.range.last)
            if (tokens.size >= limit) break
        }
        return tokens.take(limit)
    }
}

private class BertSession(context: Context, asset: String) {
    private val env = OrtEnvironment.getEnvironment()
    private val session = OrtSession.SessionOptions().use { options ->
        options.setIntraOpNumThreads(2)
        env.createSession(modelFile(context, asset).path, options)
    }
    fun <T> run(ids: LongArray, firstContext: Int, read: (OrtSession.Result) -> T): T {
        val shape = longArrayOf(1,ids.size.toLong())
        fun tensor(values: LongArray) = OnnxTensor.createTensor(env, LongBuffer.wrap(values), shape)
        tensor(ids).use { input ->
            tensor(LongArray(ids.size) { 1L }).use { mask ->
                tensor(LongArray(ids.size) { if (it >= firstContext) 1L else 0L }).use { types ->
                    val inputs = mapOf("input_ids" to input, "attention_mask" to mask, "token_type_ids" to types)
                    return session.run(inputs.filterKeys { it in session.inputNames }).use(read)
                }
            }
        }
    }
}

data class Answer(val quote: String, val source: Note, val margin: Float)

class Encoder(private val context: Context) {
    private val tokenizer by lazy { WordPiece(context) }
    private val encoder by lazy { BertSession(context,"encoder.onnx") }
    private val reader by lazy { BertSession(context,"reader.onnx") }
    fun embed(text: String): FloatArray {
        val ids = (listOf(101L) + tokenizer.tokenize(text,254).map { it.id } + 102L).toLongArray()
        return encoder.run(ids, ids.size) { result ->
            val sequence = (result[0] as OnnxTensor).floatBuffer
            val vector = FloatArray(384)
            repeat(ids.size) { for (i in vector.indices) vector[i] += sequence.get() }
            val norm = sqrt(vector.sumOf { (it * it).toDouble() }).toFloat().coerceAtLeast(1e-8f)
            FloatArray(vector.size) { vector[it] / norm }
        }
    }

    fun answer(question: String, matches: List<Match>): Answer? {
        val prefix = listOf(101L) + tokenizer.tokenize(question,64).map { it.id } + 102L
        return matches.take(3).mapNotNull { hit ->
            val tokens = tokenizer.tokenize(hit.excerpt,255)
            val ids = (prefix + tokens.map { it.id } + 102L).toLongArray()
            reader.run(ids,prefix.size) { result ->
                val starts = (result.get("start_logits").get() as OnnxTensor).floatBuffer
                val ends = (result.get("end_logits").get() as OnnxTensor).floatBuffer
                val noAnswer = starts[0] + ends[0]
                var margin = 1.5f
                var answer: Answer? = null
                for (i in tokens.indices) {
                    for (j in i until minOf(i+32,tokens.size)) {
                        val score = starts[prefix.size+i] + ends[prefix.size+j] - noAnswer
                        if (score > margin) {
                            margin = score
                            answer = Answer(hit.excerpt.substring(tokens[i].first,tokens[j].last+1),hit.note,score)
                        }
                    }
                }
                answer
            }
        }.maxByOrNull { it.margin }
    }
}
