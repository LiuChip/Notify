package com.example.qqaihelper.ui

import com.example.qqaihelper.data.Event
import com.example.qqaihelper.data.Item
import com.example.qqaihelper.data.ItemType
import java.time.Instant
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TodayAgendaTest {
    private val zone = ZoneId.of("Asia/Shanghai")
    private val now = Instant.parse("2026-12-31T04:00:00Z").toEpochMilli()

    @Test fun localMidnightSeparatesDatesWithoutDroppingEarlierOverdueTasks() {
        val overdue = todayFixture(1, "2026-12-30T15:59:59.999Z")
        val lateToday = todayFixture(2, "2026-12-30T16:00:00.000Z")
        val tonight = todayFixture(3, "2026-12-31T15:59:59.999Z")
        val tomorrow = todayFixture(4, "2026-12-31T16:00:00.000Z")
        val agenda = todayAgenda(
            listOf(group(tonight, tomorrow), group(overdue, lateToday)), emptyList(), now, zone
        )
        assertEquals(listOf(lateToday, tonight), agenda.today)
        assertEquals(listOf(tomorrow), agenda.tomorrow)
        assertEquals(listOf(overdue), agenda.earlier)
    }

    @Test fun completedAndUndatedTasksNeverLeakLegacyAnchorsIntoTheFocusList() {
        val completed = todayFixture(1).copy(done = true)
        val undated = todayFixture(2).copy(dueAt = null)
        val memo = todayFixture(3).copy(type = ItemType.MEMO)
        val malformed = todayFixture(4, "invalid")
        val rows = listOf(completed, undated, memo, malformed)
        val agenda = todayAgenda(listOf(group(*rows.toTypedArray())), rows, now, zone)
        assertTrue(agenda.today.isEmpty())
        assertTrue(agenda.tomorrow.isEmpty())
        assertEquals(TodayReview(0, 1, 1), agenda.evening)
    }

    @Test fun usesTheNextOccurrenceAndOnlyAppliesAnEventWindowToItsOwnSchedule() {
        val end = "2027-01-01T15:59:59.999Z"
        val event = Event(3, "Trip", null, "active", "2026-12-29T16:00:00.000Z", end, null, end, null)
        val multiDay = todayFixture(1, end).copy(
            type = ItemType.SCHEDULE, eventId = event.id, dueRaw = "2026-12-30 至 2027-01-01"
        )
        val task = todayFixture(2, end).copy(eventId = event.id)
        val recurring = todayFixture(3, "2025-01-01T00:00:00.000Z").copy(
            nextOccurrence = "2026-12-31T11:00:00.000Z"
        )
        val later = multiDay.copy(id = 4, nextOccurrence = "2027-01-15T00:00:00.000Z")
        val agenda = todayAgenda(
            listOf(group(multiDay, task, later).copy(event = event), group(recurring)), emptyList(), now, zone
        )
        assertEquals(listOf(recurring, multiDay), agenda.today)
        assertEquals(listOf(multiDay, task), agenda.tomorrow)
        assertEquals(TodayReview(0, 1, 0), agenda.evening)
    }

    @Test fun reviewUsesSevenLocalDatesAndExcludesTomorrow() {
        val history = listOf(
            todayFixture(1, "2026-12-24T15:59:59.999Z"),
            todayFixture(2, "2026-12-24T16:00:00.000Z").copy(done = true),
            todayFixture(3).copy(type = ItemType.SCHEDULE),
            todayFixture(4),
            todayFixture(5, "2026-12-31T16:00:00.000Z")
        )
        val agenda = todayAgenda(emptyList(), history, now, zone)
        assertEquals(TodayReview(1, 1, 0), agenda.evening)
        assertEquals(TodayReview(1, 2, 1), agenda.week)
    }

    private fun group(vararg items: Item) = EventGroup(null, items.toList(), 0, 0, 0)
}

internal fun todayFixture(id: Long, time: String = "2026-12-31T08:00:00.000Z") = Item(
    id = id, eventId = null, type = ItemType.TASK, title = "Task $id", due = time,
    dueInferred = false, dueRaw = null, nextOccurrence = null, rrule = null, done = false,
    content = null, sourceItems = null, mergedInto = null, deletedAt = null, sourceApp = null,
    sourceSender = null, importance = null, aiCreated = false, createdAt = time, updatedAt = null,
)
