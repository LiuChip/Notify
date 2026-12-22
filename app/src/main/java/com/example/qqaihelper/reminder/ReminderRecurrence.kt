package com.example.qqaihelper.reminder

import com.example.qqaihelper.data.ScheduleTime
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

/** Calendar recurrence for wall-clock reminders. Rules are intentionally small and validated. */
object ReminderRecurrence {
    private val days = mapOf(
        "MO" to DayOfWeek.MONDAY, "TU" to DayOfWeek.TUESDAY, "WE" to DayOfWeek.WEDNESDAY,
        "TH" to DayOfWeek.THURSDAY, "FR" to DayOfWeek.FRIDAY, "SA" to DayOfWeek.SATURDAY,
        "SU" to DayOfWeek.SUNDAY,
    )

    fun weeklyRule(date: LocalDate) = "FREQ=WEEKLY;BYDAY=${days.entries.single { it.value == date.dayOfWeek }.key}"
    fun monthlyRule(date: LocalDate) = "FREQ=MONTHLY;BYMONTHDAY=${date.dayOfMonth}"

    fun normalize(rule: String): String {
        if (rule == "FREQ=DAILY") return rule
        if (rule.startsWith("FREQ=WEEKLY;BYDAY=")) {
            val keys = rule.substringAfter("BYDAY=").split(',')
            require(keys.isNotEmpty() && keys.all { it in days } && keys.distinct().size == keys.size)
            return "FREQ=WEEKLY;BYDAY=${keys.sortedBy { days.getValue(it).value }.joinToString(",")}"
        }
        if (rule.startsWith("FREQ=MONTHLY;BYMONTHDAY=")) {
            val day = rule.substringAfter("BYMONTHDAY=").toIntOrNull()
            require(day in 1..31)
            return "FREQ=MONTHLY;BYMONTHDAY=$day"
        }
        throw IllegalArgumentException("Unsupported reminder recurrence rule")
    }

    /** Returns the next local-calendar occurrence strictly after [afterMillis]. */
    fun nextAfter(afterMillis: Long, rule: String, localTime: String, zone: ZoneId): Long {
        val normalized = normalize(rule)
        val time = LocalTime.parse(localTime)
        val after = Instant.ofEpochMilli(afterMillis).atZone(zone)
        val start = after.toLocalDate()
        fun epoch(date: LocalDate) = date.atTime(time).atZone(zone).toInstant().toEpochMilli()
        return when {
            normalized == "FREQ=DAILY" -> {
                val today = epoch(start)
                if (today > afterMillis) today else epoch(start.plusDays(1))
            }
            normalized.startsWith("FREQ=WEEKLY;") -> {
                val allowed = normalized.substringAfter("BYDAY=").split(',').map { days.getValue(it) }.toSet()
                (0..14).asSequence().map { start.plusDays(it.toLong()) }.first { it.dayOfWeek in allowed && epoch(it) > afterMillis }
                    .let(::epoch)
            }
            else -> {
                val day = normalized.substringAfter("BYMONTHDAY=").toInt()
                (0..2400).asSequence().map { start.withDayOfMonth(1).plusMonths(it.toLong()) }
                    .filter { day <= it.lengthOfMonth() }
                    .map { it.withDayOfMonth(day) }.first { epoch(it) > afterMillis }.let(::epoch)
            }
        }
    }

    fun nextIso(afterMillis: Long, rule: String, localTime: String, zone: ZoneId): String =
        ScheduleTime.iso(nextAfter(afterMillis, rule, localTime, zone))
}
