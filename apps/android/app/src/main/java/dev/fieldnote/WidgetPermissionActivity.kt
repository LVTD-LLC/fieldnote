package dev.fieldnote

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.widget.Toast

/** First-use permission screen. Subsequent widget taps go directly to the service. */
class WidgetPermissionActivity : Activity() {
    private val book get() = application as Notebook
    private var waitingForService = false
    private val started: () -> Unit = {
        if (waitingForService && !book.starting) finishAndRemoveTask()
    }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        book.listeners += started
        if (state != null) {
            waitingForService = state.getBoolean("waitingForService")
            started()
            return
        }
        if (hasMic()) startCapture()
        else {
            val permissions = mutableListOf(Manifest.permission.RECORD_AUDIO)
            if (Build.VERSION.SDK_INT >= 33) permissions += Manifest.permission.POST_NOTIFICATIONS
            requestPermissions(permissions.toTypedArray(), 1)
        }
    }

    private fun hasMic() = checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    override fun onRequestPermissionsResult(code: Int, names: Array<String>, results: IntArray) {
        super.onRequestPermissionsResult(code, names, results)
        if (code != 1) return
        if (hasMic()) startCapture()
        else {
            Toast.makeText(this, "Allow microphone access to record from the widget.", Toast.LENGTH_LONG).show()
            finishAndRemoveTask()
        }
    }

    private fun startCapture() {
        if (book.active != null) { finishAndRemoveTask(); return }
        waitingForService = true
        if (book.starting) return
        book.starting = true
        try {
            CaptureService.start(this)
        } catch (e: RuntimeException) {
            book.starting = false
            Toast.makeText(this, "Couldn't start recording. Tap the widget to try again.", Toast.LENGTH_LONG).show()
            finishAndRemoveTask()
        }
    }

    override fun onSaveInstanceState(state: Bundle) {
        super.onSaveInstanceState(state)
        state.putBoolean("waitingForService", waitingForService)
    }

    override fun onDestroy() {
        book.listeners -= started
        super.onDestroy()
    }
}
