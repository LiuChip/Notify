package com.example.qqaihelper.ui

import com.example.qqaihelper.data.Event
import com.example.qqaihelper.data.ItemType
import java.time.Instant
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Test

class ScheduleHomeFilterTest {
    private val zone = ZoneId.of("Asia/Shanghai")
    private val now = Instant.parse("2026-12-31T04:00:00Z").toEpochMilli()

    @Test fun priorityUsesTheDeadlineBeforeRemindersAndKeepsUndatedTasks() {
        val late = todayFixture(1, "2026-12-30T14:00:00.000Z")
        val thisMorning = todayFixture(2, "2026-12-31T03:00:00.000Z")
        val due = todayFixture(3, "2026-12-31T07:00:00.000Z")
        val next = todayFixture(4, "2027-01-01T12:00:00.000Z")
        val reminded = todayFixture(5, "2027-01-02T14:00:00.000Z")
        val undated = todayFixture(6).copy(dueAt = null)
        val timeline = listOf(late, thisMorning, due, undated, next, reminded)
        val reminders = mapOf(
            due.id to listOf("2026-12-31T00:00:00.000Z", due.due),
            reminded.id to listOf("2026-12-31T01:00:00.000Z"),
            undated.id to listOf("2026-12-31T02:00:00.000Z"),
        )
        val index = indexHomeItems(timeline, listOf(EventGroup(null, timeline, 0, 6, 0)), reminders, now, zone)
        val state = ScheduleUiState(timeline = timeline, todayIds = index.todayIds, byPriority = index.byPriority)
        assertEquals(timeline, state.homeItems())
        assertEquals(listOf(late, thisMorning, due, reminded, undated, next), state.homeItems(priority = true))
        assertEquals(listOf(late, thisMorning, due, reminded, undated), state.homeItems(HOME_TODAY, true))
        assertEquals(listOf(late, thisMorning, due, undated, reminded), state.homeItems(HOME_TODAY))
    }

    @Test fun ongoingEventAndNextOccurrenceUseTheirOwnTimeWindows() {
        val end = "2027-01-02T15:59:59.999Z"
        val event = Event(4, "Project", null, "active", "2026-12-29T16:00:00.000Z", end, null, end, null)
        val window = todayFixture(1, end).copy(type = ItemType.SCHEDULE, eventId = event.id)
        val future = todayFixture(2, end).copy(eventId = event.id)
        val recurring = todayFixture(3, "2025-01-01T00:00:00.000Z").copy(nextOccurrence = "2026-12-31T11:00:00.000Z")
        val rows = listOf(window, future, recurring)
        val groups = listOf(EventGroup(event, listOf(window, future), 1, 1, 0), EventGroup(null, listOf(recurring), 0, 1, 0))
        val index = indexHomeItems(rows, groups, emptyMap(), now, zone)
        assertEquals(setOf(window.id, recurring.id), index.todayIds)
    }
}
