package com.example.qqaihelper.ui

import com.example.qqaihelper.data.Item
import com.example.qqaihelper.data.ItemType
import com.example.qqaihelper.data.ScheduleTime
import com.example.qqaihelper.data.allDayLabel
import com.example.qqaihelper.data.isOverdueTask
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeParseException

/** Counts by local due date, including completed tasks that are absent from the effective set. */
internal data class TodayReview(val schedules: Int, val tasks: Int, val completed: Int)

internal data class TodayAgenda(
    val today: List<Item>,
    val tomorrow: List<Item>,
    val earlier: List<Item>,
    val evening: TodayReview,
    val week: TodayReview,
)

/** Keep earlier overdue tasks visible separately, without suppressing the tomorrow view. */
internal fun todayAgenda(
    groups: List<EventGroup>,
    history: List<Item>,
    now: Long,
    zone: ZoneId,
): TodayAgenda {
    val date = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
    val next = date.plusDays(1)
    val weekStart = date.minusDays(6)
    val nowIso = ScheduleTime.iso(now)
    fun localDate(text: String?): LocalDate? = try {
        text?.let { Instant.parse(it).atZone(zone).toLocalDate() }
    } catch (_: DateTimeParseException) {
        null
    }

    val today = mutableListOf<Item>()
    val tomorrow = mutableListOf<Item>()
    val earlier = mutableListOf<Item>()
    for (group in groups) {
        for (item in group.items) {
            if (item.done || item.type == ItemType.MEMO || item.dueAt == null) continue
            val end = localDate(item.nextOccurrence ?: item.dueAt) ?: continue
            if (end < date) {
                if (item.isOverdueTask(nowIso)) earlier += item
                continue
            }
            // A group can also hold unrelated tasks. Only use its interval for the corresponding
            // schedule, never a sibling's deadline or a recurrence's original occurrence.
            val start = if (item.type == ItemType.SCHEDULE && item.nextOccurrence == null) {
                localDate(group.event?.takeIf { it.endAt == item.dueAt }?.startAt)
                    ?: item.allDayLabel(zone)?.let { LocalDate.parse(it.take(10)) }
            } else null
            if ((start ?: end) <= date) today += item
            if ((start ?: end) <= next && end >= next) tomorrow += item
        }
    }

    val order = compareBy<Item>({ it.nextOccurrence ?: it.dueAt }, { it.id })
    // History filters by the original deadline. Include active recurrences whose current
    // occurrence moved into this week, even when the series started before the search window.
    val recurring = (today.asSequence() + earlier.asSequence()).filter { it.nextOccurrence != null }
    val dated = (history.asSequence() + recurring).distinctBy { it.id }.mapNotNull { item ->
        if (item.type == ItemType.MEMO || item.dueAt == null) return@mapNotNull null
        val due = localDate(item.nextOccurrence ?: item.dueAt) ?: return@mapNotNull null
        if (due in weekStart..date) due to item else null
    }.toList()
    fun review(from: LocalDate): TodayReview {
        val entries = dated.filter { it.first >= from }.map { it.second }
        val tasks = entries.filter { it.type == ItemType.TASK }
        return TodayReview(entries.size - tasks.size, tasks.size, tasks.count { it.done })
    }
    return TodayAgenda(
        today.sortedWith(order), tomorrow.sortedWith(order), earlier.sortedWith(order),
        review(date), review(weekStart)
    )
}
