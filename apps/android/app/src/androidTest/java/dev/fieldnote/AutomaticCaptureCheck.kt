package dev.fieldnote

import android.content.Context
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import java.time.ZonedDateTime

object AutomaticCaptureCheck {
    fun windows() {
        val day = RecordingPlan(RecordingMode.DAILY, 9 * 60, 17 * 60)
        val overnight = RecordingPlan(RecordingMode.DAILY, 22 * 60, 6 * 60)
        fun checkAt(plan: RecordingPlan, now: String, recording: Boolean, next: String) {
            val state = plan.window(ZonedDateTime.parse(now))
            check(state.record == recording && state.next == ZonedDateTime.parse(next).toInstant()) { "$now: $state" }
        }
        checkAt(day, "2026-11-24T08:59Z", false, "2026-11-24T09:00Z")
        checkAt(day, "2026-11-24T09:00Z", true, "2026-11-24T17:00Z")
        checkAt(day, "2026-11-24T17:00Z", false, "2026-11-25T09:00Z")
        checkAt(overnight, "2026-11-25T01:00Z", true, "2026-11-25T06:00Z")
        val dst = RecordingPlan(RecordingMode.DAILY, 150, 240)
        checkAt(dst,"2026-03-29T01:59+01:00[Europe/Madrid]",false,"2026-03-29T03:00+02:00")
        checkAt(dst,"2026-10-25T02:45+01:00[Europe/Madrid]",true,"2026-10-25T04:00+01:00")
        check(RecordingPlan(RecordingMode.CONTINUOUS).window(ZonedDateTime.now()) == RecordingPlan.Window(true))
    }

    fun transcribeDuringCapture(context: Context, library: Library, ai: Intelligence, fixture: File) {
        val dir = File(context.cacheDir,"live-minute-${System.nanoTime()}").apply { mkdirs() }
        val processor = Executors.newSingleThreadExecutor()
        val jobs = mutableListOf<Future<*>>()
        val ids = mutableListOf<Long>()
        fun next() = library.begin(true, automatic = true).also { ids += it }
        fun file(id: Long) = File(dir,"$id.wav")
        val input = fixture.readBytes()
        val speech = input.copyOfRange(44,input.size)
        val first = next()
        try {
            AudioSegments(first,true,::next,::file) { id, duration ->
                library.change(id,"pending",duration)
                jobs += processor.submit { ai.transcribe(context,library,id,file(id)) }
            }.use { capture ->
                var remaining = AudioSegments.MINUTE_BYTES.toInt()
                while (remaining > 0) {
                    val n = minOf(remaining,speech.size)
                    capture.write(speech,n)
                    remaining -= n
                }
                capture.write(speech,speech.size)
                jobs.single().get(120,TimeUnit.SECONDS)
                check(library.get(ids.last())?.state == "capturing")
                check(library.get(first)?.transcript?.contains("country",true) == true && !file(first).exists())
            }
            jobs.last().get(120,TimeUnit.SECONDS)
            check(library.get(ids.last())?.state == "ready" && !file(ids.last()).exists())
            ids.forEach(library::remove)
        } finally { processor.shutdownNow(); dir.deleteRecursively() }
    }

    fun segments(directory: File, library: Library, fixture: File) {
        val dir = File(directory,"segments-${System.nanoTime()}").apply { mkdirs() }
        fun next() = library.begin(deleteAudio = true, automatic = true)
        fun file(id: Long) = File(dir,"$id.wav")
        val first = next()
        val completed = mutableListOf<Pair<Long,Long>>()
        val minute = AudioSegments.MINUTE_BYTES.toInt()
        val input = ByteArray(minute + 48_000) { (it % 113).toByte() }
        try {
            AudioSegments(first,true,::next,::file) { id, duration ->
                completed += id to duration
                library.change(id,"pending",duration)
            }.use { segments ->
                // One source read crosses the boundary. No sample may be repeated or dropped.
                segments.write(input,input.size)
                check(completed == listOf(first to 60_000L))
                val full = file(first).readBytes()
                check(full.copyOfRange(44,full.size).contentEquals(input.copyOfRange(0,minute)))
            }
            check(completed.map { it.second } == listOf(60_000L,1500L))
            val tail = completed.last().first
            val partial = file(tail).readBytes()
            check(partial.copyOfRange(44,partial.size).contentEquals(input.copyOfRange(minute,input.size)))
            library.change(tail,"silent")
            library.discardSilentSegment(tail,file(tail))
            check(library.get(tail) == null && !file(tail).exists())
            library.change(first,"failed")
            library.cleanUpAudio(first,file(first))
            check(file(first).exists())
            val text = "A successfully transcribed minute."
            library.save(first,text,Annotation(text,listOf("Thought"),emptyList(),emptyList()))
            library.cleanUpAudio(first,file(first))
            check(!file(first).exists() && library.get(first)?.transcript == text)
            // Manual silence still retains its source for retry.
            val manual = library.begin(true)
            fixture.copyTo(file(manual))
            library.change(manual,"silent")
            library.discardSilentSegment(manual,file(manual))
            check(file(manual).exists())
        } finally { dir.deleteRecursively() }
    }
}
