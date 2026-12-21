package com.example.qqaihelper.agent

import com.example.qqaihelper.data.EventSummary
import com.example.qqaihelper.data.Item
import com.example.qqaihelper.data.ItemType
import com.example.qqaihelper.data.RecurrenceCalculator
import com.example.qqaihelper.data.ScheduleTime
import com.example.qqaihelper.data.allDayLabel
import java.time.LocalDate
import java.time.Instant
import java.time.ZoneId
import java.time.temporal.ChronoUnit

internal data class BusyInterval(
    val startMillis: Long, val endMillis: Long, val itemId: Long? = null, val title: String? = null,
)
internal data class FreeInterval(val startMillis: Long, val endMillis: Long)

/** Calendar availability uses actual schedules only. Tasks and notes never block time. */
internal object ScheduleAvailability {
    const val DEFAULT_UNTIMED_DURATION_MS = 60 * 60 * 1000L

    data class Snapshot(
        val busy: List<BusyInterval>,
        val uncertain: Int,
        val staleRecurrences: Int,
        val defaultDurationCount: Int,
    )

    /** A recurrence is expanded from its original date even if maintenance has advanced nextOccurrence.
     * This also includes occurrences starting before the query but ending inside it. */
    fun snapshot(
        items: List<Item>,
        events: Map<Long, EventSummary>,
        zone: ZoneId,
        start: Long,
        end: Long,
        now: Long,
    ): Snapshot {
        require(start < end)
        val blocks = mutableListOf<BusyInterval>()
        var uncertain = 0
        var stale = 0
        var defaultDurationCount = 0
        for (item in items) {
            if (!item.isOpenSchedule()) continue
            val event = item.eventId?.let(events::get)
            if (item.eventId != null && event == null) uncertain++
            if (event?.status == "archived") continue
            val before = blocks.size
            fun add(block: BusyInterval) {
                if (block.startMillis < end && block.endMillis > start) {
                    blocks += block.copy(itemId = item.id, title = item.title)
                }
            }
            try {
                val base = interval(item, event, zone, DEFAULT_UNTIMED_DURATION_MS)
                if (base == null) {
                    uncertain++
                    continue
                }
                val anchor = item.dueAt?.let(ScheduleTime::epoch) ?: base.startMillis
                val next = item.nextOccurrence?.let(ScheduleTime::epoch)
                val rule = item.rrule
                if (rule == null) {
                    if (next == null) add(base)
                    else {
                        add(base.shift(anchor, next, zone))
                        uncertain++
                    }
                } else {
                    if (next == null || next < now) stale++
                    // Search backwards by the full event length plus a day for a timezone transition.
                    val lookback = base.endMillis - base.startMillis + 86_400_000L
                    var cursor = start - lookback - 1
                    var remaining = 256
                    try {
                        while (remaining-- > 0) {
                            val occurrence = RecurrenceCalculator.next(cursor, anchor, rule, zone) ?: break
                            val block = base.shift(anchor, occurrence, zone)
                            if (block.startMillis >= end) break
                            add(block)
                            cursor = occurrence
                        }
                        if (remaining < 0) uncertain++
                    } catch (_: IllegalArgumentException) {
                        // Unsupported rule: preserve the known occurrence, flag the unseen ones.
                        add(base.shift(anchor, next ?: anchor, zone))
                        uncertain++
                    }
                }
                if (blocks.size > before && event?.endAt == null && base.endMillis - base.startMillis == DEFAULT_UNTIMED_DURATION_MS) {
                    defaultDurationCount++
                }
            } catch (_: java.time.DateTimeException) {
                uncertain++
            } catch (_: ArithmeticException) {
                uncertain++
            }
        }
        return Snapshot(blocks.sortedBy { it.startMillis }, uncertain, stale, defaultDurationCount)
    }

    private fun BusyInterval.shift(anchor: Long, occurrence: Long, zone: ZoneId): BusyInterval {
        if (anchor == occurrence) return this
        val firstDay = Instant.ofEpochMilli(anchor).atZone(zone).toLocalDate()
        val day = Instant.ofEpochMilli(occurrence).atZone(zone).toLocalDate()
        val days = ChronoUnit.DAYS.between(firstDay, day)
        fun shifted(millis: Long) = Instant.ofEpochMilli(millis).atZone(zone).plusDays(days).toInstant().toEpochMilli()
        val start = if (startMillis == anchor) occurrence else shifted(startMillis)
        val end = if (endMillis == anchor) occurrence else shifted(endMillis)
        return BusyInterval(start, if (end > start) end else start + (endMillis - startMillis))
    }

    private fun Item.isOpenSchedule() =
        type == ItemType.SCHEDULE && !done && deletedAt == null && mergedInto == null

    private fun interval(item: Item, event: EventSummary?, zone: ZoneId, defaultDuration: Long): BusyInterval? {
        if (item.dueInferred || event?.status == "archived") return null
        allDayWindow(item.copy(nextOccurrence = null).allDayLabel(zone), zone)?.let { return it }
        // A multi-item container's overall dates need not describe the current appointment.
        val timed = event?.takeIf { it.itemCount == 1 || item.dueAt == it.startAt || item.dueAt == it.endAt }
        val start = (timed?.startAt ?: item.dueAt)?.let(ScheduleTime::epoch) ?: return null
        val end = timed?.endAt?.let(ScheduleTime::epoch)
        return BusyInterval(start, end?.takeIf { it > start } ?: (start + defaultDuration))
    }

    fun busyIntervals(
        items: List<Item>,
        events: Map<Long, EventSummary>,
        zone: ZoneId,
        defaultDurationMillis: Long = DEFAULT_UNTIMED_DURATION_MS,
    ): List<BusyInterval> {
        require(defaultDurationMillis > 0)
        return items.asSequence()
            .filter { it.isOpenSchedule() }
            .mapNotNull { item -> interval(item, item.eventId?.let(events::get), zone, defaultDurationMillis) }
            .toList()
    }

    /** Returns sorted, merged, half-open free ranges clipped to the requested date window. */
    fun freeIntervals(
        busy: List<BusyInterval>,
        windowStartMillis: Long,
        windowEndMillis: Long,
        minimumDurationMillis: Long,
    ): List<FreeInterval> {
        require(windowStartMillis < windowEndMillis)
        require(minimumDurationMillis > 0)
        val clipped = busy.mapNotNull { interval ->
            val start = maxOf(interval.startMillis, windowStartMillis)
            val end = minOf(interval.endMillis, windowEndMillis)
            if (end > start) start to end else null
        }.sortedBy { it.first }

        val merged = mutableListOf<BusyInterval>()
        for ((start, end) in clipped) {
            val last = merged.lastOrNull()
            if (last == null || start > last.endMillis) merged += BusyInterval(start, end)
            else merged[merged.lastIndex] = BusyInterval(last.startMillis, maxOf(last.endMillis, end))
        }

        val free = mutableListOf<FreeInterval>()
        var cursor = windowStartMillis
        for (block in merged) {
            if (block.startMillis - cursor >= minimumDurationMillis) {
                free += FreeInterval(cursor, block.startMillis)
            }
            cursor = maxOf(cursor, block.endMillis)
        }
        if (windowEndMillis - cursor >= minimumDurationMillis) free += FreeInterval(cursor, windowEndMillis)
        return free
    }

    private fun allDayWindow(label: String?, zone: ZoneId): BusyInterval? {
        if (label == null) return null
        return runCatching {
            val startDate = LocalDate.parse(label.take(10))
            val endDate = if (" 至 " in label) LocalDate.parse(label.substringAfter(" 至 ").take(10)) else startDate
            require(!endDate.isBefore(startDate))
            BusyInterval(
                startDate.atStartOfDay(zone).toInstant().toEpochMilli(),
                endDate.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli(),
            )
        }.getOrNull()
    }
}
