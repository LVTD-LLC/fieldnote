package dev.fieldnote

import android.content.SharedPreferences
import android.os.Bundle
import java.time.*

enum class RecordingMode { MANUAL, DAILY, CONTINUOUS }

data class RecordingPlan(val mode: RecordingMode = RecordingMode.MANUAL,
                         val start: Int = 9 * 60, val end: Int = 17 * 60) {
    init {
        require(start in 0..1439 && end in 0..1439)
        require(mode != RecordingMode.DAILY || start != end)
    }

    data class Window(val record: Boolean, val next: Instant? = null)

    fun window(now: ZonedDateTime): Window {
        if (mode != RecordingMode.DAILY) return Window(mode == RecordingMode.CONTINUOUS)
        val day = now.toLocalDate()
        val instant = now.toInstant()
        fun edge(date: LocalDate, minute: Int, closing: Boolean): Instant {
            val local = date.atStartOfDay().plusMinutes(minute.toLong())
            val zone = now.zone
            val transition = zone.rules.getTransition(local)
            if (transition != null && transition.isGap) return transition.instant
            val time = local.atZone(zone)
            return (if (closing) time.withLaterOffsetAtOverlap() else time.withEarlierOffsetAtOverlap()).toInstant()
        }
        val windows = (-1L..2L).map { offset ->
            val date = day.plusDays(offset)
            edge(date, start, false) to edge(if (end < start) date.plusDays(1) else date, end, true)
        }
        val active = windows.any { (open, close) -> instant >= open && instant < close }
        val next = windows.flatMap { listOf(it.first, it.second) }.filter { it > instant }.minOrNull()
        return Window(active, next)
    }

    fun save(prefs: SharedPreferences) {
        prefs.edit().putString("mode",mode.name).putInt("start",start).putInt("end",end).apply()
    }
    fun bundle() = Bundle().apply {
        putString("mode",mode.name); putInt("start",start); putInt("end",end)
    }
    companion object {
        fun load(prefs: SharedPreferences) = RecordingPlan(
            RecordingMode.valueOf(prefs.getString("mode", "MANUAL")!!),
            prefs.getInt("start",540), prefs.getInt("end",1020))
        fun from(bundle: Bundle) = RecordingPlan(RecordingMode.valueOf(bundle.getString("mode")!!),
            bundle.getInt("start"),bundle.getInt("end"))
        fun clock(minute: Int) = LocalTime.of(minute / 60, minute % 60).toString()
    }
}
