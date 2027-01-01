package com.example.qqaihelper.agent

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.qqaihelper.data.AppGraph
import com.example.qqaihelper.data.Clock
import com.example.qqaihelper.data.IcalendarExchange
import com.example.qqaihelper.data.Item
import com.example.qqaihelper.data.ItemType
import com.example.qqaihelper.data.ScheduleDbHelper
import com.example.qqaihelper.data.ScheduleTime
import com.example.qqaihelper.data.allDayLabel
import com.example.qqaihelper.data.inTransaction
import com.example.qqaihelper.reminder.ReminderStore
import java.time.ZoneId
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ScheduleItemPatchTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val utc = ZoneId.of("UTC")
    private val now = ScheduleTime.epoch("2035-01-01T00:00:00.000Z")
    private val graph = AppGraph(context, object : Clock { override fun now() = now })
    private val db get() = graph.helper.writableDatabase
    private val meeting = Item(
        id = 0, eventId = null, type = ItemType.SCHEDULE, title = "答辩",
        due = "2035-01-04T15:00:00.000Z", dueInferred = false, dueRaw = "2035-01-04 15:00",
        nextOccurrence = null, rrule = null, done = false, content = "带上报告",
        sourceItems = null, mergedInto = null, deletedAt = null, sourceApp = "app",
        sourceSender = "sender", importance = null, aiCreated = false,
        createdAt = ScheduleTime.iso(now), updatedAt = null,
    )

    @After fun close() {
        graph.close()
        context.deleteDatabase(ScheduleDbHelper.DATABASE_NAME)
    }

    private fun create(item: Item = meeting) = checkNotNull(graph.items.get(graph.items.create(item, now)))

    private fun plan(item: Item, vararg fields: Pair<String, Any>) =
        ScheduleItemPatch.plan(graph, item, JSONObject(mapOf(*fields)).put("item_id", item.id), utc)

    private fun commit(patch: ScheduleItemPatch, vararg specs: ReminderStore.Spec): Item {
        db.inTransaction { patch.save(now, specs.toList()) }
        return checkNotNull(graph.items.get(patch.after.id))
    }

    @Test fun optionalFieldsPreserveSourcesAndDateAndCanClearContentOrGroup() {
        val source = graph.events.createManual("课程设计", null, null, now)
        val destination = graph.events.createManual("社团招新", null, null, now)
        val row = create(meeting.copy(eventId = source))
        val patch = plan(row, "type" to "task", "event_id" to destination, "title" to "收齐简历", "content" to "")
        assertEquals(row, graph.items.get(row.id))
        assertTrue(patch.summary.contains("课程设计"))
        assertTrue(patch.summary.contains("社团招新"))
        assertTrue(patch.summary.contains("带上报告"))
        val edited = commit(patch)
        assertEquals(row.copy(type = ItemType.TASK, title = "收齐简历", content = null, eventId = destination,
            updatedAt = ScheduleTime.iso(now)), edited)
        assertFalse(patch.stillCurrent())
        val detached = commit(plan(edited, "remove_from_event" to true, "done" to true))
        assertNull(detached.eventId)
        assertTrue(detached.done)
        assertFalse(plan(detached, "title" to detached.title).changed)
    }

    @Test fun archivedDestinationAndConflictingArgumentsCannotMoveAnItem() {
        val destination = graph.events.createManual("实验室", null, null, now)
        val row = create()
        assertThrows(IllegalArgumentException::class.java) {
            plan(row, "event_id" to destination, "remove_from_event" to true)
        }
        val patch = plan(row, "event_id" to destination)
        graph.events.archive(destination, now)
        assertFalse(patch.stillCurrent())
        assertThrows(SchedulePatchUnavailable::class.java) { plan(row, "event_id" to destination) }
        assertEquals(row, graph.items.get(row.id))
    }

    @Test fun addingChildWhileReviewingPreventsDetachingChildrenOrChangingParentType() {
        val parent = create(meeting.copy(type = ItemType.TASK))
        val patch = plan(parent, "type" to "memo")
        val child = create(meeting.copy(type = ItemType.TASK, parentId = parent.id))
        assertFalse(patch.stillCurrent())
        assertThrows(SchedulePatchUnavailable::class.java) { plan(parent, "type" to "memo") }
        assertThrows(SchedulePatchUnavailable::class.java) { plan(child, "type" to "schedule") }
        val childPatch = plan(child, "title" to "更新子任务")
        assertTrue(childPatch.stillCurrent())
        graph.items.setDone(parent.id, true, now)
        assertFalse(childPatch.stillCurrent())
    }

    @Test fun removingDeadlineRequiresAnExplicitReminderAndAtomicRollback() {
        val original = create(meeting.copy(type = ItemType.TASK))
        val patch = plan(original, "clear_due" to true)
        assertThrows(IllegalArgumentException::class.java) { commit(patch) }
        assertEquals(original, graph.items.get(original.id))
        val trigger = "2035-01-04T14:30:00.000Z"
        val updated = commit(patch, ReminderStore.Spec(trigger, "准备出发"))
        assertNull(updated.dueAt)
        assertNull(updated.dueRaw)
        assertEquals(trigger, ReminderStore.list(db, original.id).single { it.status == "scheduled" }.triggerAt)
        assertThrows(IllegalArgumentException::class.java) { plan(updated, "clear_due" to true, "start_date" to "2035-01-11") }
        val restored = commit(plan(updated, "start_date" to "2035-01-11"))
        assertEquals("2035-01-11T23:59:59.999Z", restored.dueAt)
    }

    @Test fun conversionToRangeAndBackKeepsEventAndItemTimesConsistent() {
        val row = create()
        val range = commit(plan(row, "all_day" to true, "end_date" to "2035-01-06"))
        val eventId = checkNotNull(range.eventId)
        assertEquals("2035-01-04 至 2035-01-06", range.allDayLabel(utc))
        assertEquals("2035-01-04T00:00:00.000Z", graph.events.get(eventId)?.startAt)
        assertEquals(range.dueAt, graph.events.get(eventId)?.endAt)
        val shortened = commit(plan(range, "end_date" to "2035-01-04", "title" to "展示日"))
        assertEquals("展示日", graph.events.get(eventId)?.title)
        assertEquals("2035-01-04 全天", shortened.allDayLabel(utc))
        assertThrows(IllegalArgumentException::class.java) { plan(shortened, "end_date" to "2035-01-03") }
        val timed = commit(plan(shortened, "all_day" to false, "start_time" to "16:00"))
        assertEquals("2035-01-04T16:00:00.000Z", timed.dueAt)
        assertNull(timed.allDayLabel(utc))
        assertNull(graph.events.get(eventId)?.startAt)
        assertNull(graph.events.get(eventId)?.endAt)
    }

    @Test fun datesOnSharedGroupCannotBeSilentlyOverwritten() {
        val eventId = graph.events.createManual("实验室", null, null, now)
        val row = create(meeting.copy(eventId = eventId))
        val approved = plan(row, "all_day" to true)
        create(meeting.copy(eventId = eventId, title = "另一条"))
        assertFalse(approved.stillCurrent())
        assertThrows(SchedulePatchUnavailable::class.java) { plan(row, "all_day" to true) }
    }

    @Test fun thisOccurrenceKeepsIdAndLaterOccurrencesUseOriginalTimeAndTitle() {
        val series = create(meeting.copy(rrule = "FREQ=DAILY", nextOccurrence = "2035-01-06T15:00:00.000Z"))
        assertThrows(SchedulePatchUnavailable::class.java) { plan(series, "start_time" to "16:00") }
        val same = plan(series, "scope" to "this", "start_time" to "15:00")
        assertFalse(same.changed)
        val once = plan(series, "scope" to "this", "title" to "临时调整", "start_time" to "16:00")
        val updated = commit(once)
        assertEquals(series.id, updated.id)
        assertNull(updated.rrule)
        assertNull(updated.nextOccurrence)
        assertEquals("2035-01-06T16:00:00.000Z", updated.dueAt)
        val later = checkNotNull(graph.items.get(checkNotNull(once.continuationId)))
        assertEquals(series.title, later.title)
        assertEquals(series.rrule, later.rrule)
        assertEquals("2035-01-07T15:00:00.000Z", later.nextOccurrence)
        assertEquals(later.dueAt, later.nextOccurrence)
        assertEquals(later.dueAt, ReminderStore.list(db, later.id).single().triggerAt)
    }

    @Test fun futureRuleChangeUsesDisplayedOccurrenceAndCanReturnToSingle() {
        val row = create(meeting.copy(rrule = "FREQ=DAILY", nextOccurrence = "2035-01-06T15:00:00.000Z"))
        val adjusted = commit(plan(row, "scope" to "future", "recurrence" to "FREQ=DAILY;INTERVAL=3", "start_time" to "11:10"))
        assertEquals("2035-01-06T11:10:00.000Z", adjusted.dueAt)
        assertEquals(adjusted.nextOccurrence, adjusted.dueAt)
        assertEquals("FREQ=DAILY;INTERVAL=3", adjusted.rrule)
        val single = commit(plan(adjusted, "scope" to "future", "recurrence" to "NONE"))
        assertNull(single.rrule)
        assertNull(single.nextOccurrence)
        assertEquals(adjusted.dueAt, single.dueAt)
        for (rule in listOf("FREQ=DAILY;FREQ=DAILY", "FREQ=WEEKLY", "FREQ=DAILY;INTERVAL=0", "FREQ=DAILY;BYDAY=TU")) {
            assertThrows(IllegalArgumentException::class.java) { plan(single, "recurrence" to rule) }
        }
    }

    @Test fun newAmbiguousOrMissingLocalClockTimesAreRejected() {
        val row = create()
        val zone = ZoneId.of("America/New_York")
        for ((day, time) in listOf("2035-03-11" to "02:30", "2035-11-04" to "01:30")) {
            val args = JSONObject().put("start_date", day).put("start_time", time)
            assertThrows(IllegalArgumentException::class.java) { ScheduleItemPatch.plan(graph, row, args, zone) }
        }
    }

    @Test fun importedMeetingRetainsDurationAndExportsTheNewInterval() {
        val start = "2035-01-04T14:00:00.000Z"
        val group = graph.events.createManual(meeting.title, ScheduleTime.epoch(start), ScheduleTime.epoch(meeting.due), now)
        val imported = create(meeting.copy(eventId = group, sourceApp = IcalendarExchange.SOURCE, sourceSender = "meeting@sample"))
        assertEquals(start, ScheduleItemPatch.reminderAnchor(imported, graph.events.getSummary(group), utc))
        val patch = plan(imported, "start_time" to "16:00")
        assertTrue(patch.summary.contains("2035-01-04 16:00 至 2035-01-04 17:00"))
        val changes = JSONObject("""{"reminders":[{"action":"create","minutes_before":10}]}""")
        val alert = ScheduleReminderPatch.plan(changes, emptyList(), patch.after, patch.reminderAnchor(utc), now, utc)
        assertEquals("2035-01-04T15:50:00.000Z", alert.add.single().triggerAt)
        val saved = commit(patch)
        assertEquals("2035-01-04T17:00:00.000Z", saved.dueAt)
        val output = checkNotNull(IcalendarExchange(utc).fromItem(saved, graph.events.get(group)))
        assertEquals("2035-01-04T16:00:00.000Z", output.startAt)
        assertEquals(saved.dueAt, output.endAt)
        assertEquals("meeting@sample", output.uid)
    }

    @Test fun splittingAnImportedSeriesDoesNotDuplicateItsCalendarUid() {
        val first = create(meeting.copy(rrule = "FREQ=DAILY", nextOccurrence = meeting.dueAt,
            sourceApp = IcalendarExchange.SOURCE, sourceSender = "daily@sample"))
        val patch = plan(first, "scope" to "this", "start_time" to "16:00")
        val once = commit(patch)
        val series = checkNotNull(graph.items.get(checkNotNull(patch.continuationId)))
        val calendar = IcalendarExchange(utc)
        assertEquals("daily@sample", calendar.fromItem(once, null)?.uid)
        assertNotEquals("daily@sample", checkNotNull(calendar.fromItem(series, null)).uid)
    }
}
