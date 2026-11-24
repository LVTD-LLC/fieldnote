package dev.fieldnote

import android.app.*
import android.content.Context
import android.content.Intent
import android.media.*
import android.os.IBinder
import android.os.Handler
import android.os.Looper
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs

object Wav {
    fun finish(file: File) {
        RandomAccessFile(file, "rw").use { out ->
            val count = (out.length() - 44).coerceAtLeast(0).toInt()
            val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
                put("RIFF".toByteArray()); putInt(count + 36); put("WAVEfmt ".toByteArray()); putInt(16)
                putShort(1); putShort(1); putInt(16000); putInt(32000); putShort(2); putShort(16)
                put("data".toByteArray()); putInt(count)
            }
            out.seek(0); out.write(header.array())
        }
    }
}

class CaptureService : Service() {
    private val book get() = application as Notebook
    @Volatile private var running = false
    override fun onBind(intent: Intent?): IBinder? = null
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == "stop") {
            val requested = intent.data?.lastPathSegment?.toLongOrNull()
            if (requested == null || requested == book.active) running = false
            if (book.active == null) {
                CaptureWidget.refresh(this)
                stopSelf(startId)
            }
            return START_NOT_STICKY
        }
        if (book.active != null) return START_NOT_STICKY
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel("capture", "Recording", NotificationManager.IMPORTANCE_LOW))
        val stop = PendingIntent.getService(this, 1, Intent(this, CaptureService::class.java).setAction("stop"), PendingIntent.FLAG_IMMUTABLE)
        val open = PendingIntent.getActivity(this, 2, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val notification = Notification.Builder(this, "capture").setSmallIcon(R.drawable.mic)
            .setContentTitle("Recording a thought").setContentText("Tap stop to save and transcribe")
            .setUsesChronometer(true).setOngoing(true).setContentIntent(open)
            .addAction(Notification.Action.Builder(null, "Stop & save", stop).build()).build()
        try {
            startForeground(7, notification)
        } catch (e: SecurityException) {
            // A previously rendered widget may outlive a one-time microphone grant.
            book.starting = false
            CaptureWidget.refresh(this)
            book.refresh()
            android.widget.Toast.makeText(this, "Check microphone access and tap Record again.", android.widget.Toast.LENGTH_LONG).show()
            stopSelf(startId)
            return START_NOT_STICKY
        }
        val id = book.library.begin(book.autoDeleteAudio)
        book.active = id; book.starting = false; running = true; book.refresh()
        CaptureWidget.refresh(this)
        Thread({ capture(id) }, "fieldnote-capture").start()
        return START_NOT_STICKY
    }
    @android.annotation.SuppressLint("MissingPermission")
    private fun capture(id: Long) {
        val file = book.audio(id)
        var recorder: AudioRecord? = null
        var failure: String? = null
        try {
            val min = AudioRecord.getMinBufferSize(16000, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            require(min > 0)
            val mic = AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, 16000,
                AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(min * 2, 6400))
            recorder = mic
            mic.startRecording()
            check(mic.recordingState == AudioRecord.RECORDSTATE_RECORDING)
            val buffer = ShortArray(1600)
            val bytes = ByteBuffer.allocate(buffer.size * 2).order(ByteOrder.LITTLE_ENDIAN)
            file.outputStream().buffered().use { out ->
                out.write(ByteArray(44))
                while (running) {
                    val n = mic.read(buffer, 0, buffer.size)
                    check(n >= 0)
                    if (n == 0) continue
                    bytes.clear()
                    var peak = 0
                    for (i in 0 until n) { bytes.putShort(buffer[i]); peak = maxOf(peak, abs(buffer[i].toInt())) }
                    book.peak = peak / 32768f
                    out.write(bytes.array(), 0, n * 2)
                }
            }
        } catch (e: Exception) {
            failure = "Recording was interrupted. Check microphone access and available storage."
        } finally {
            runCatching { recorder?.stop() }; recorder?.release()
        }
        val saved = file.length() > 44
        if (saved) {
            Wav.finish(file)
            book.library.change(id, "pending", (file.length() - 44) / 32)
        } else { book.library.remove(id); file.delete() }
        Handler(Looper.getMainLooper()).post {
            book.active = null; book.peak = 0f; book.captureError = failure
            stopForeground(STOP_FOREGROUND_REMOVE); stopSelf()
            CaptureWidget.refresh(this)
            book.refresh()
            if (saved) book.process(id)
        }
    }
    override fun onDestroy() { running = false; super.onDestroy() }
    companion object {
        fun start(context: Context) = context.startForegroundService(Intent(context, CaptureService::class.java))
        fun stop(context: Context) = context.startService(Intent(context, CaptureService::class.java).setAction("stop"))
    }
}
