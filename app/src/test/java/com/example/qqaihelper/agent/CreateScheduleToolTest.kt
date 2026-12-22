package com.example.qqaihelper.agent

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.qqaihelper.data.AppGraph
import com.example.qqaihelper.data.Clock
import com.example.qqaihelper.data.ItemType
import com.example.qqaihelper.data.ScheduleDbHelper
import com.example.qqaihelper.data.ScheduleTime
import com.example.qqaihelper.reminder.ReminderStore
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.json.JSONObject

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CreateScheduleToolTest {
    private lateinit var context: Context
    private lateinit var graph: AppGraph
    private val now = Instant.parse("2026-12-15T09:00:00Z").toEpochMilli()
    private val clock = object : Clock { override fun now() = now }

    @Before fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        context.deleteDatabase(ScheduleDbHelper.DATABASE_NAME)
        graph = AppGraph(context, clock)
    }

    @After fun tearDown() {
        graph.close()
        context.deleteDatabase(ScheduleDbHelper.DATABASE_NAME)
    }

    private fun day(value: String) = LocalDate.parse(value).atStartOfDay(ZoneId.systemDefault())
        .toInstant().toEpochMilli()

    @Test fun ongoingPeriodKeepsBothDatesAndIsFoundInTheMiddleOfTheWindow() = runBlocking {
        val result = execute("""{"title":"本科生教评","start_date":"2026-12-14","end_date":"2026-12-31"}""")
        assertEquals("created", result.getString("status"))
        assertTrue(result.getString("message").contains("2026-12-14 至 2026-12-31"))
        val item = graph.items.queryEffective(now).single()
        assertEquals("本科生教评", item.title)
        assertEquals(ItemType.SCHEDULE, item.type)
        assertFalse(item.dueInferred)
        assertTrue(item.aiCreated)
        val event = checkNotNull(graph.events.get(checkNotNull(item.eventId)))
        assertEquals(ScheduleTime.iso(day("2026-12-14")), event.startAt)
        assertEquals(ScheduleTime.iso(day("2027-01-01") - 1), event.endAt)
        assertEquals(event.endAt, item.due)
        assertEquals(item, graph.items.search("教评", day("2026-12-17"), day("2026-12-18")).single())
        assertTrue(graph.items.search("教评", null, day("2026-12-14")).isEmpty())
        assertTrue(graph.items.search("教评", day("2027-01-01")).isEmpty())
        assertEquals(item, graph.items.queryEffective(day("2027-01-01") - 1).single())
        assertTrue(graph.items.queryEffective(day("2027-01-01")).isEmpty())
    }

    private suspend fun execute(raw: String) = CreateScheduleTool(graph.decisionApplier, clock, "用户原文").execute(JSONObject(raw))

    @Test fun sameEndDateDoesNotBlockOtherWindowsButIdenticalWindowIsNotWrittenTwice() = runBlocking {
        val first = """{"title":"报名","start_date":"2026-12-28","end_date":"2027-01-03"}"""
        assertEquals("created", execute(first).getString("status"))
        assertEquals("already_exists", execute(first).getString("status"))
        assertEquals("created", execute(first.replace("报名", "选课")).getString("status"))
        assertEquals(2, graph.items.queryEffective(now).size)
        assertTrue(graph.drafts.listPending().isEmpty())
    }

    @Test fun rejectsBadDatesTimesAndUntrustedFieldsWithoutWriting() = runBlocking {
        for (fields in listOf(
            """"start_date":"2026-12-16","end_date":"2026-12-10"""",
            """"start_date":"2026-12-16","end_date":"2026-12-32"""",
            """"start_date":"2026-12-16","start_time":"24:60"""",
            """"start_date":"2026-12-16","start_time":"15:00","target_event_id":1""",
            """"start_date":"2026-12-16","start_time":"15:00","confidence":1.2""",
            """"start_date":"2026-12-16"""", """"start_time":"12:00"""",
        )) {
            assertEquals(fields, "invalid_arguments", execute("""{"title":"会议",$fields}""").getString("status"))
        }
        assertEquals("past", execute("""{"title":"旧","start_date":"2026-12-11","end_date":"2026-12-13"}""").getString("status"))
        assertEquals("past", execute("""{"title":"旧","start_date":"2026-12-13","start_time":"17:00"}""").getString("status"))
        assertTrue(graph.events.listWithSummary().isEmpty())
        assertTrue(graph.items.search("").isEmpty())
        assertTrue(graph.drafts.listPending().isEmpty())
    }

    @Test fun lowConfidenceWindowIsOnlyADraftAndPreservesBothDates() = runBlocking {
        val draft = execute("""{"title":"报名","start_date":"2026-12-16","end_date":"2026-12-20","confidence":0.6}""")
        assertEquals("draft", draft.getString("status"))
        assertTrue(graph.events.listWithSummary().isEmpty())
        assertTrue(graph.items.queryEffective(now).isEmpty())
        val proposed = JSONObject(graph.drafts.listPending().single().proposedJson)
        assertEquals(ScheduleTime.iso(day("2026-12-16")), proposed.getString("all_day_start"))
        assertEquals(ScheduleTime.iso(day("2026-12-21") - 1), proposed.getString("due_text"))
    }

    @Test fun allDayWindowDoesNotBlockLateMeetingsAndCanBeUndone() = runBlocking {
        val raw = """{"title":"报名","start_date":"2026-12-16","end_date":"2026-12-20"}"""
        assertEquals("created", execute(raw).getString("status"))
        val item = graph.items.queryEffective(now).single()
        assertEquals(null, com.example.qqaihelper.data.ConflictDetector.findConflict(day("2026-12-21") - 30000, listOf(item)))
        val undo = com.example.qqaihelper.data.AiUndoRepository(context, graph.helper, clock)
        assertEquals(1, undo.undoLatestBatch())
        assertTrue(graph.items.queryEffective(now).isEmpty())
    }

    @Test fun meetingUsesLocalTimeAndConflictsGoToDraft() = runBlocking {
        val meeting = """{"title":"会议","start_date":"2026-12-16","start_time":"17:00"}"""
        assertEquals("created", execute(meeting).getString("status"))
        assertEquals("draft", execute(meeting.replace("会议", "另一个会议")).getString("status"))
        val item = graph.items.queryEffective(now).single()
        assertEquals(ScheduleTime.iso(day("2026-12-16") + 17 * 3600000), item.due)
        assertTrue(item.aiCreated)
        assertEquals(1, graph.drafts.listPending().size)
    }

    @Test fun undatedTaskRequiresAConfirmedExplicitReminderAndPersistsItAtomically() = runBlocking {
        val noReminder = execute("""{"title":"提交申请","type":"task"}""")
        assertEquals("invalid_arguments", noReminder.getString("status"))
        assertTrue(graph.items.search("提交申请").isEmpty())

        val raw = """{"title":"提交申请","type":"task","reminder_at":"2026-12-16T09:30:00Z","reminder_frequency":"WEEKLY"}"""
        val declined = CreateScheduleTool(graph.decisionApplier, clock, "每周三提醒我提交申请", ZoneId.of("UTC")) { false }
            .execute(JSONObject(raw))
        assertEquals("declined", declined.getString("status"))
        assertTrue(graph.items.search("提交申请").isEmpty())

        val created = CreateScheduleTool(graph.decisionApplier, clock, "每周三提醒我提交申请", ZoneId.of("UTC")) { true }
            .execute(JSONObject(raw))
        assertEquals("created", created.getString("status"))
        val item = graph.items.search("提交申请").single()
        assertEquals(ItemType.TASK, item.type)
        assertEquals(null, item.dueAt)
        val reminder = ReminderStore.list(graph.helper.readableDatabase, item.id).single()
        assertTrue(reminder.explicit)
        assertEquals("2026-12-16T09:30:00.000Z", reminder.triggerAt)
        assertEquals("FREQ=WEEKLY;BYDAY=WE", reminder.recurrenceRule)
        assertEquals("09:30", reminder.localTime)
    }

    @Test fun taskDeadlineIsKeptSeparateFromItsOptionalReminder() = runBlocking {
        val result = CreateScheduleTool(graph.decisionApplier, clock, "周五前完成报告", ZoneId.of("UTC")) { true }
            .execute(JSONObject("""{"title":"完成报告","type":"task","start_date":"2026-12-18","reminder_at":"2026-12-17T09:00:00Z"}"""))
        assertEquals("created", result.getString("status"))
        val item = graph.items.search("完成报告").single()
        assertEquals("2026-12-18T23:59:59.999Z", item.dueAt)
        assertEquals("2026-12-17T09:00:00.000Z", ReminderStore.list(graph.helper.readableDatabase, item.id)
            .single { it.explicit }.triggerAt)
    }
}
