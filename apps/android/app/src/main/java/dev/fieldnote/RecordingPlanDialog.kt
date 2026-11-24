package dev.fieldnote

import android.app.Activity
import android.app.AlertDialog
import android.app.TimePickerDialog
import android.text.format.DateFormat
import android.view.View
import android.widget.*

fun Activity.showRecordingPlan(current: RecordingPlan, apply: (RecordingPlan) -> Unit) {
    val panel = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(22),dp(8),dp(22),dp(8)) }
    val group = RadioGroup(this)
    var mode = current.mode
    var start = current.start
    var end = current.end
    val choices = listOf(RecordingMode.MANUAL to "Manual", RecordingMode.DAILY to "Daily schedule",
        RecordingMode.CONTINUOUS to "24/7 recording")
    for ((value, name) in choices) {
        val radio = RadioButton(this).apply { id = View.generateViewId(); text = name; tag = value }
        group.addView(radio)
        if (mode == value) group.check(radio.id)
    }
    panel.addView(group)
    val times = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    val from = Button(this).apply { isAllCaps = false }
    val until = Button(this).apply { isAllCaps = false }
    times.addView(from); times.addView(until)
    panel.addView(times)
    val summary = TextView(this).apply { setTextColor(mute); textSize = 15f; setPadding(0,dp(12),0,0) }
    panel.addView(summary)
    fun update() {
        times.visibility = if (mode == RecordingMode.DAILY) View.VISIBLE else View.GONE
        from.text = "Start   ${RecordingPlan.clock(start)}"
        until.text = "Stop   ${RecordingPlan.clock(end)}" + if (end < start) " · next day" else ""
        summary.text = when (mode) {
            RecordingMode.MANUAL -> "Start recordings from the app or widget."
            RecordingMode.DAILY -> "Uses local time every day. The microphone is idle outside this window."
            RecordingMode.CONTINUOUS -> "Starts immediately and runs until you turn it off."
        } + if (mode == RecordingMode.MANUAL) "" else " Each minute is transcribed locally and its audio is deleted after processing. Reapply after reboot."
    }
    fun pick(value: Int, chosen: (Int) -> Unit) {
        TimePickerDialog(this, { _, h, m -> chosen(h * 60 + m); update() }, value / 60, value % 60,
            DateFormat.is24HourFormat(this)).show()
    }
    from.setOnClickListener { pick(start) { start = it } }
    until.setOnClickListener { pick(end) { end = it } }
    group.setOnCheckedChangeListener { _, id -> mode = group.findViewById<RadioButton>(id).tag as RecordingMode; update() }
    update()
    val dialog = AlertDialog.Builder(this).setTitle("Recording mode").setView(ScrollView(this).apply { addView(panel) })
        .setNegativeButton("Cancel",null).setPositiveButton("Apply",null).create()
    dialog.setOnShowListener {
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            if (mode == RecordingMode.DAILY && start == end) {
                summary.text = "Choose different start and stop times, or select 24/7 recording."
            } else {
                dialog.dismiss(); apply(RecordingPlan(mode,start,end))
            }
        }
    }
    dialog.show()
}
