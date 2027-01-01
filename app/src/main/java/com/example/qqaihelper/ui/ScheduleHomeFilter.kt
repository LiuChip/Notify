package com.example.qqaihelper.ui

import com.example.qqaihelper.data.Item
import com.example.qqaihelper.data.ScheduleTime
import com.example.qqaihelper.data.isOverdueTask
import java.time.ZoneId

// Persisted event IDs are positive. These values belong to the filter strip only.
internal const val HOME_ALL = 0L
internal const val HOME_TODAY = -1L

/** Switching views changes only the order. Search and date restrictions already apply to both. */
internal fun ScheduleUiState.homeItems(filterId: Long = HOME_ALL, priority: Boolean = false): List<Item> {
    val source = if (priority) byPriority else timeline
    return when (filterId) {
        HOME_ALL -> source
        HOME_TODAY -> source.filter { it.id in todayIds }
        else -> source.filter { it.eventId == filterId }
    }
}

internal data class HomeIndex(val todayIds: Set<Long>, val byPriority: List<Item>)

/** Build the two views off the main thread. History search can find completed or archived
 * entries, but only effective items qualify for Today, including after a reminder fires. */
internal fun indexHomeItems(
    rows: List<Item>,
    groups: List<EventGroup>,
    reminders: Map<Long, List<String>>,
    now: Long,
    zone: ZoneId,
): HomeIndex {
    val agenda = todayAgenda(groups, emptyList(), now, zone)
    val nowIso = ScheduleTime.iso(now)
    val today = agenda.today.mapTo(mutableSetOf()) { it.id }
    val overdue = mutableSetOf<Long>()
    val reminded = mutableSetOf<Long>()
    for (group in groups) {
        for (item in group.items) {
            if (item.isOverdueTask(nowIso)) overdue.add(item.id)
            if (!reminders[item.id].isNullOrEmpty()) reminded.add(item.id)
        }
    }
    fun rank(item: Item): Int = when (item.id) {
        in overdue -> 0
        in today -> 1
        in reminded -> 2
        else -> 3
    }
    val ordered = rows.sortedWith(compareBy<Item> { rank(it) }.thenBy {
        if (rank(it) == 2) reminders[it.id]?.first() else it.nextOccurrence ?: it.dueAt ?: it.due
    }.thenBy { it.id })
    return HomeIndex(today + overdue + reminded, ordered)
}
