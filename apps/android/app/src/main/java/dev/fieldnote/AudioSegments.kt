package dev.fieldnote

import java.io.BufferedOutputStream
import java.io.Closeable
import java.io.File

/** Owns only the WAV files. The caller keeps one AudioRecord alive across all rotations. */
class AudioSegments(private val firstId: Long, private val segmented: Boolean,
                    private val nextId: () -> Long, private val audio: (Long) -> File,
                    private val completed: (Long, Long) -> Unit) : Closeable {
    private var id = firstId
    private var output: BufferedOutputStream? = null
    private var count = 0L
    private var needsId = false

    fun write(bytes: ByteArray, length: Int) {
        var offset = 0
        while (offset < length) {
            if (output == null) {
                if (needsId) id = nextId()
                needsId = false
                output = audio(id).outputStream().buffered()
                output!!.write(ByteArray(44))
            }
            val size = if (segmented) minOf((MINUTE_BYTES - count).toInt(), length - offset) else length - offset
            output!!.write(bytes, offset, size)
            offset += size
            count += size
            if (segmented && count == MINUTE_BYTES) finishSegment()
        }
    }

    private fun finishSegment() {
        output?.close()
        output = null
        val file = audio(id)
        val actual = (file.length() - 44).coerceAtLeast(0)
        if (actual > 0) Wav.finish(file)
        needsId = true
        count = 0
        completed(id, actual / 32)
    }
    override fun close() {
        if (!needsId) finishSegment()
    }
    companion object { const val MINUTE_BYTES = 16_000L * 2 * 60 }
}
