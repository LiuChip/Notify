package com.example.qqaihelper.agent

import com.example.qqaihelper.data.AllDayWindow
import com.example.qqaihelper.data.EventSummary
import com.example.qqaihelper.data.Item
import com.example.qqaihelper.data.ItemType
import com.example.qqaihelper.data.ScheduleTime
import java.time.LocalDate
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ScheduleAvailabilityTest {
    @Test fun onlyOpenExplicitSchedulesOccupyTimeAndUntimedEventsUseSixtyMinutes() {
        val zone = ZoneId.of("UTC")
        val start = LocalDate.parse("2026-12-22").atTime(10, 0).atZone(zone).toInstant().toEpochMilli()
        val schedule = item(1, ItemType.SCHEDULE, start)
        val task = item(2, ItemType.TASK, start)
        val memo = item(3, ItemType.MEMO, start)
        val inferred = item(4, ItemType.SCHEDULE, start, dueInferred = true)
        val completed = item(5, ItemType.SCHEDULE, start, done = true)

        assertEquals(
            listOf(BusyInterval(start, start + 60 * 60_000L)),
            ScheduleAvailability.busyIntervals(listOf(schedule, task, memo, inferred, completed), emptyMap(), zone),
        )
    }

    @Test fun allDayEventsCoverEveryLocalHourAcrossDstAndExplicitRangesArePreserved() {
        val zone = ZoneId.of("America/Los_Angeles")
        val startDate = LocalDate.parse("2026-03-08")
        val endDate = startDate.plusDays(1)
        val window = AllDayWindow(startDate, startDate)
        val due = ScheduleTime.iso(window.endMillis(zone))
        val allDay = item(1, ItemType.SCHEDULE, window.endMillis(zone), eventId = 7, dueRaw = window.label, due = due)
        val timedStart = startDate.atTime(13, 0).atZone(zone).toInstant().toEpochMilli()
        val timedEnd = startDate.atTime(15, 30).atZone(zone).toInstant().toEpochMilli()
        val timed = item(2, ItemType.SCHEDULE, timedStart, eventId = 8)
        val events = mapOf(
            7L to summary(7, null, due),
            8L to summary(8, ScheduleTime.iso(timedStart), ScheduleTime.iso(timedEnd)),
        )

        val blocks = ScheduleAvailability.busyIntervals(listOf(allDay, timed), events, zone)
        assertEquals(2, blocks.size)
        assertEquals(startDate.atStartOfDay(zone).toInstant().toEpochMilli(), blocks.first().startMillis)
        assertEquals(endDate.atStartOfDay(zone).toInstant().toEpochMilli(), blocks.first().endMillis)
        assertEquals(timedStart, blocks.last().startMillis)
        assertEquals(timedEnd, blocks.last().endMillis)
        assertEquals(23 * 60 * 60_000L, blocks.first().endMillis - blocks.first().startMillis)
    }

    @Test fun overlappingAndOutOfRangeEventsAreMergedBeforeFreeSlotsAreComputed() {
        val free = ScheduleAvailability.freeIntervals(
            listOf(
                BusyInterval(20, 40),
                BusyInterval(30, 50),
                BusyInterval(100, 120),
                BusyInterval(-30, 5),
            ),
            windowStartMillis = 0,
            windowEndMillis = 150,
            minimumDurationMillis = 20,
        )

        assertEquals(listOf(FreeInterval(50, 100), FreeInterval(120, 150)), free)
        assertTrue(free.all { it.endMillis - it.startMillis >= 20 })
    }

    private fun item(
        id: Long,
        type: ItemType,
        dueMillis: Long,
        dueInferred: Boolean = false,
        done: Boolean = false,
        eventId: Long? = null,
        dueRaw: String? = null,
        due: String = ScheduleTime.iso(dueMillis),
    ) = Item(
        id = id,
        eventId = eventId,
        type = type,
        title = "item $id",
        due = due,
        dueInferred = dueInferred,
        dueRaw = dueRaw,
        nextOccurrence = null,
        rrule = null,
        done = done,
        content = null,
        sourceItems = null,
        mergedInto = null,
        deletedAt = null,
        sourceApp = null,
        sourceSender = null,
        importance = null,
        aiCreated = false,
        createdAt = ScheduleTime.iso(0),
        updatedAt = null,
        dueAt = due,
    )

    private fun summary(id: Long, startAt: String?, endAt: String?) = EventSummary(
        id = id,
        title = "event $id",
        category = null,
        status = "active",
        startAt = startAt,
        endAt = endAt,
        itemCount = 1,
        scheduleCount = 1,
        taskCount = 0,
        taskDone = 0,
        taskOpen = 0,
    )
}
