package com.example.qqaihelper.agent

import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

/** Only trusted timestamps can be shortened. Never infer a date by parsing a title or a label. */
internal data class ClockChange(
    val date: LocalDate,
    val from: LocalTime,
    val to: LocalTime,
    val reminder: Boolean,
    val note: String?,
    val minutesBefore: Long?,
) {
    companion object {
        fun between(
            from: String?, to: String?, zone: ZoneId,
            reminder: Boolean = false, note: String? = null, minutesBefore: Long? = null,
        ): ClockChange? {
            val start = Instant.parse(from ?: return null).atZone(zone)
            val end = Instant.parse(to ?: return null).atZone(zone)
            if (start.toLocalDate() != end.toLocalDate() || start.offset != end.offset ||
                listOf(start, end).any { it.second != 0 || it.nano != 0 ||
                    zone.rules.getValidOffsets(it.toLocalDateTime()).size != 1 }) return null
            return ClockChange(start.toLocalDate(), start.toLocalTime(), end.toLocalTime(), reminder, note, minutesBefore)
        }
    }
}

/** Keep field names separate from untrusted titles, labels and multiline body text. */
internal data class ScheduleChange(
    val label: String, val value: String, val previous: String? = null, val clock: ClockChange? = null,
) {
    fun describe() = "$label　" + (previous?.let { "$it → " } ?: "") + value
}

internal data class ScheduleReview(
    val title: String, val item: String, val itemId: Long, val changes: List<ScheduleChange>,
) {
    val reference get() = "$item  ·  #$itemId"
    val summary get() = (listOf(reference) + changes.map { it.describe() }).joinToString("\n\n")
    val sharedDate: LocalDate? get() {
        val day = changes.firstOrNull()?.clock?.date ?: return null
        return day.takeIf { changes.all { it.clock?.date == day } }
    }
}

internal fun displayRecurrence(rule: String): String {
    val parts = rule.split(';').associate { it.substringBefore('=') to it.substringAfter('=') }
    val n = parts["INTERVAL"]?.toIntOrNull() ?: 1
    val days = mapOf("MO" to "一", "TU" to "二", "WE" to "三", "TH" to "四", "FR" to "五", "SA" to "六", "SU" to "日")
    return when (parts["FREQ"]) {
        "DAILY" -> if (n == 1) "每天" else "每 $n 天"
        "WEEKLY" -> (if (n == 1) "每周" else "每 $n 周的周") +
            parts["BYDAY"].orEmpty().split(',').joinToString("、") { days[it] ?: it }
        "MONTHLY" -> "每月 ${parts["BYMONTHDAY"]} 日"
        else -> rule
    } + (parts["UNTIL"]?.let { "，截至 $it" } ?: "")
}
