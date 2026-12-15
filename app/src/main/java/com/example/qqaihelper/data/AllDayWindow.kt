package com.example.qqaihelper.data

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** Inclusive local date window. Its last millisecond is a visibility deadline, not an appointment. */
internal data class AllDayWindow(val start: LocalDate, val end: LocalDate) {
    init { require(!end.isBefore(start)) }

    val label: String get() = if (start == end) "$start 全天" else "$start 至 $end"
    fun startMillis(zone: ZoneId) = start.atStartOfDay(zone).toInstant().toEpochMilli()
    fun endMillis(zone: ZoneId) = end.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli() - 1
}

// dueRaw holds the canonical display label for chat-created windows. Never treat an arbitrary
// deadline as a window or display the old range after the user changes the deadline.
internal fun Item.allDayLabel(zone: ZoneId = ZoneId.systemDefault()): String? {
    val label = dueRaw ?: return null
    if (eventId == null || dueInferred || nextOccurrence != null) return null
    return runCatching {
        val end = Instant.parse(due).atZone(zone).toLocalDate()
        val window = AllDayWindow(LocalDate.parse(label.take(10)), end)
        window.label.takeIf { it == label && ScheduleTime.iso(window.endMillis(zone)) == due }
    }.getOrNull()
}
