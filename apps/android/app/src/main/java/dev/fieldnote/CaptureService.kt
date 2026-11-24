package dev.fieldnote

import android.app.*
import android.content.*
import android.media.*
import android.os.*
import java.time.ZonedDateTime
import android.util.Log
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
    private val main = Handler(Looper.getMainLooper())
    private var plan = RecordingPlan()
    private var drainVersion = 0L
    private var draining = false
    private var foreground = false
    private var destroyed = false
    private class Session(val firstId: Long, val automatic: Boolean) {
        @Volatile var running = true
    }
    private var session: Session? = null
    private val boundary = Runnable { reconcile() }
    private val clockChanged = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) { if (book.armed) reconcile() }
    }
    private val alarms get() = getSystemService(AlarmManager::class.java)
    private val alarmIntent by lazy {
        PendingIntent.getService(this, 41, Intent(this, CaptureService::class.java).setAction(BOUNDARY),
            PendingIntent.FLAG_IMMUTABLE)
    }

    override fun onCreate() {
        super.onCreate()
        registerReceiver(clockChanged, IntentFilter().apply {
            addAction(Intent.ACTION_TIME_CHANGED); addAction(Intent.ACTION_TIMEZONE_CHANGED)
        })
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel("capture", "Recording", NotificationManager.IMPORTANCE_LOW))
    }
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            CONFIGURE -> {
                val requested = RecordingPlan.from(requireNotNull(intent.extras))
                if (requested.mode == RecordingMode.DAILY && !canSchedule(this)) {
                    report("Allow alarms and reminders to enable daily recording.")
                    if (!foreground) stopSelf(startId)
                    return START_NOT_STICKY
                }
                if (requested.mode != RecordingMode.MANUAL && !foreground) {
                    plan = requested
                    if (!promote()) return START_NOT_STICKY
                }
                setPlan(requested)
                reconcile()
            }
            BOUNDARY -> if (foreground && book.armed) reconcile() else if (!foreground) stopSelf(startId)
            "stop" -> {
                val target = intent.data?.lastPathSegment?.toLongOrNull()
                if (target == null || target == session?.firstId) {
                    if (book.armed && (session?.automatic == true || session == null)) disablePlan()
                    session?.running = false
                }
                if (session == null) reconcile()
            }
            else -> {
                if (intent == null) {
                    val saved = RecordingPlan.load(book.planPrefs)
                    if (saved.mode == RecordingMode.MANUAL || !promote()) {
                        stopSelf(startId); return START_NOT_STICKY
                    }
                    setPlan(saved)
                    reconcile()
                } else if (session == null && promote()) startSession(false)
            }
        }
        return if (book.armed) START_STICKY else START_NOT_STICKY
    }

    private fun setPlan(value: RecordingPlan) {
        plan = value
        plan.save(book.planPrefs)
        book.armed = plan.mode != RecordingMode.MANUAL
    }
    private fun disablePlan() = setPlan(plan.copy(mode = RecordingMode.MANUAL))

    private fun reconcile() {
        if (destroyed) return
        main.removeCallbacks(boundary)
        alarms.cancel(alarmIntent)
        val window = plan.window(ZonedDateTime.now())
        window.next?.let { next ->
            try {
                alarms.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, next.toEpochMilli(), alarmIntent)
                // The in-process deadline also handles short windows inside the idle-alarm quota.
                main.postDelayed(boundary, (next.toEpochMilli()-System.currentTimeMillis()).coerceAtLeast(1))
            } catch (e: SecurityException) {
                disablePlan()
                report("Daily recording stopped. Allow alarms and reminders to enable it again.")
                reconcile()
                return
            }
        }
        val current = session
        if (current == null && window.record) startSession(true)
        else if (current != null && current.automatic != window.record) current.running = false
        if (session == null && !book.armed && !draining) {
            stopForeground(STOP_FOREGROUND_REMOVE); foreground = false; stopSelf()
        } else updateNotification()
        book.refresh()
        CaptureWidget.refresh(this)
    }

    private fun report(message: String) {
        book.starting = false
        book.captureError = message
        book.refresh()
    }
    private fun promote(): Boolean {
        if (foreground) return true
        try {
            startForeground(7, notification())
            foreground = true
            return true
        } catch (e: RuntimeException) {
            Log.w("Fieldnote", "Microphone service could not start", e)
            report("Open Fieldnote and check microphone access to start recording.")
            CaptureWidget.refresh(this)
            stopSelf()
            return false
        }
    }

    private fun notification(): Notification {
        val open = PendingIntent.getActivity(this, 2, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(this, 1, Intent(this, CaptureService::class.java).setAction("stop"), PendingIntent.FLAG_IMMUTABLE)
        val current = session
        val waiting = current == null && plan.mode == RecordingMode.DAILY
        val title = when {
            draining && current == null && !waiting -> "Finishing transcription"
            waiting -> "Daily recording is armed"
            current?.automatic == true && plan.mode == RecordingMode.DAILY -> "Scheduled recording"
            current?.automatic == true -> "24/7 recording"
            else -> "Recording a thought"
        }
        val text = when {
            draining && current == null && !waiting -> "Microphone off · Saving the last audio blocks"
            waiting -> "Microphone idle · Starts at ${RecordingPlan.clock(plan.start)}"
            current?.automatic == true -> "Transcribing one minute at a time"
            else -> "Tap stop to save and transcribe"
        }
        val builder = Notification.Builder(this, "capture").setSmallIcon(R.drawable.mic)
            .setContentTitle(title).setContentText(text).setOngoing(true).setOnlyAlertOnce(true)
            .setUsesChronometer(current != null).setWhen(if (current == null) System.currentTimeMillis() else book.sessionStartedAt)
            .setContentIntent(open)
        if (waiting || current != null) builder.addAction(Notification.Action.Builder(null,
            if (waiting || current?.automatic == true) "Turn off" else "Stop & save", stop).build())
        return builder.build()
    }
    private fun updateNotification() {
        if (foreground) getSystemService(NotificationManager::class.java).notify(7, notification())
    }

    private fun startSession(automatic: Boolean) {
        draining = false
        drainVersion++
        val first = book.library.begin(automatic || book.autoDeleteAudio, automatic)
        val current = Session(first, automatic)
        session = current
        book.sessionStartedAt = System.currentTimeMillis()
        book.active = first; book.starting = false; book.automaticSession = automatic
        updateNotification(); CaptureWidget.refresh(this); book.refresh()
        Thread({ capture(current) }, "fieldnote-capture").start()
    }

    @android.annotation.SuppressLint("MissingPermission", "WakelockTimeout")
    private fun capture(current: Session) {
        var recorder: AudioRecord? = null
        var failure: Exception? = null
        val wake = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Fieldnote:audio")
        val segments = AudioSegments(current.firstId, current.automatic,
            { book.library.begin(true, automatic = true) }, book::audio) { id, duration ->
            if (book.audio(id).length() > 44) {
                book.library.change(id, "pending", duration)
                book.process(id)
            } else {
                book.audio(id).delete()
                book.library.remove(id)
            }
        }
        try {
            // Released in finally, including when the user stops or the microphone fails.
            wake.acquire()
            val min = AudioRecord.getMinBufferSize(16000, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            require(min > 0)
            val mic = AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, 16000,
                AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(min * 2, 32000))
            recorder = mic
            mic.startRecording()
            check(mic.recordingState == AudioRecord.RECORDSTATE_RECORDING)
            val buffer = ShortArray(1600)
            val bytes = ByteBuffer.allocate(buffer.size * 2).order(ByteOrder.LITTLE_ENDIAN)
            while (current.running) {
                val n = mic.read(buffer, 0, buffer.size)
                check(n >= 0)
                if (n == 0) continue
                bytes.clear()
                var peak = 0
                for (i in 0 until n) { bytes.putShort(buffer[i]); peak = maxOf(peak, abs(buffer[i].toInt())) }
                book.peak = peak / 32768f
                segments.write(bytes.array(), n * 2)
            }
        } catch (e: Exception) {
            failure = e
        } finally {
            runCatching { recorder?.stop() }; recorder?.release()
            try { segments.close() } catch (e: Exception) { failure = e }
            if (wake.isHeld) wake.release()
        }
        main.post {
            if (destroyed || session !== current) return@post
            session = null
            book.active = null; book.automaticSession = false; book.peak = 0f
            if (failure != null) {
                Log.e("Fieldnote", "Recording interrupted", failure)
                disablePlan()
                report("Recording stopped. Check microphone access and available storage.")
            }
            if (current.automatic && !book.armed && foreground) {
                draining = true
                val version = ++drainVersion
                book.analysis.execute {
                    main.post {
                        if (!destroyed && drainVersion == version) {
                            draining = false
                            reconcile()
                        }
                    }
                }
            }
            reconcile()
        }
    }

    override fun onDestroy() {
        destroyed = true
        session?.running = false
        book.armed = false; book.starting = false; book.automaticSession = false; book.active = null
        main.removeCallbacks(boundary); alarms.cancel(alarmIntent)
        unregisterReceiver(clockChanged)
        CaptureWidget.refresh(this); book.refresh()
        super.onDestroy()
    }
    companion object {
        private const val CONFIGURE = "dev.fieldnote.CONFIGURE"
        private const val BOUNDARY = "dev.fieldnote.BOUNDARY"
        fun canSchedule(context: Context) = Build.VERSION.SDK_INT < 31 ||
            context.getSystemService(AlarmManager::class.java).canScheduleExactAlarms()
        fun configure(context: Context, plan: RecordingPlan) {
            val intent = Intent(context, CaptureService::class.java).setAction(CONFIGURE).putExtras(plan.bundle())
            if (plan.mode == RecordingMode.MANUAL) context.startService(intent) else context.startForegroundService(intent)
        }
        fun start(context: Context) = context.startForegroundService(Intent(context, CaptureService::class.java))
        fun stop(context: Context) = context.startService(Intent(context, CaptureService::class.java).setAction("stop"))
    }
}
