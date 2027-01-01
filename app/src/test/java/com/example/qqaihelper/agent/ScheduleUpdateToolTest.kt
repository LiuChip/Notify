package com.example.qqaihelper.agent

import android.Manifest
import android.content.Context
import android.database.sqlite.SQLiteException
import androidx.test.core.app.ApplicationProvider
import com.example.qqaihelper.HomeActivity
import com.example.qqaihelper.data.ScheduleDbHelper
import com.example.qqaihelper.data.ScheduleTime
import com.example.qqaihelper.reminder.ReminderRecoveryStore
import com.example.qqaihelper.reminder.ReminderStore
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ScheduleUpdateToolTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val graph = HomeActivity.graphFor(context)
    private val db get() = graph.helper.writableDatabase
    private val policy = ChatToolPolicy(context)
    private val space = ChatWorkspace(context, UUID.randomUUID().toString())
    private val reviews = mutableListOf<String>()
    private var onReview: () -> Unit = {}
    private var allow = true
    private val catalog = ToolCatalog.chat(ChatCapabilities(graph, space, policy) { _, summary ->
        reviews.add(summary)
        onReview()
        allow
    }.tools(), policy)
    private var id = 0L
    private val day = LocalDate.parse("2099-12-20")
    private fun at(hour: Int, minute: Int = 0) = ScheduleTime.iso(
        day.atTime(hour, minute).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
    )

    @Before fun setup() {
        shadowOf(RuntimeEnvironment.getApplication()).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        ChatCapability.entries.forEach { policy.setEnabled(it, true) }
        runBlocking {
            id = CreateScheduleTool(graph.decisionApplier, graph.clock, "开会").execute(
                JSONObject("""{"title":"开会","start_date":"2099-12-20","start_time":"15:00","content":"会议室"}""")
            ).getLong("item_id")
        }
    }

    @After fun close() {
        context.getSharedPreferences("chat_tools", 0).edit().clear().commit()
        space.clear()
        HomeActivity.resetGraphForTests()
        context.deleteDatabase(ScheduleDbHelper.DATABASE_NAME)
    }

    private fun rows() = ReminderStore.list(db, id)
    private fun row() = requireNotNull(graph.items.get(id))
    private fun fixed() = ReminderStore.create(db, id, ReminderStore.Spec(at(14, 50), "带资料"))
    private suspend fun change(args: String): String =
        catalog.dispatch("update_schedule", JSONObject(args).put("item_id", id)).getString("status")

    @Test fun reminderOnlyAuthorizationCannotEditItemOrDiscloseEdits() = runBlocking {
        val old = fixed()
        val item = row()
        policy.setEnabled(ChatCapability.EDIT, false)
        assertTrue(catalog.modelToolsForPrompt().any { it.name == "update_schedule" })
        assertFalse(catalog.modelToolsForPrompt().any { it.name == "delete_schedule" })
        assertTrue(runCatching {
            change("""{"title":"变更","reminder_id":$old,"reminder_at":"${at(14,30)}"}""")
        }.exceptionOrNull() is AgentPermissionDenied)
        assertTrue(reviews.isEmpty())
        assertEquals("scheduled", change("""{"reminder_id":$old,"reminder_at":"${at(14,30)}"}"""))
        assertEquals(item, row())
        assertEquals(at(14, 30), rows().single { it.explicit && it.status == "scheduled" }.triggerAt)
        assertTrue(reviews.single().contains("事项时间不变"))
    }

    @Test fun simultaneousChangesUseNewDeadlineForOffsetAndPreserveOtherReminders() = runBlocking {
        val old = fixed()
        val unrelated = ReminderStore.create(db, id, ReminderStore.Spec(at(9), "无关"))
        val before = ReminderStore.get(db, unrelated)
        val patch = """{"title":"答辩","start_time":"16:00","reminders":[{"action":"update","reminder_id":$old,"minutes_before":10}]}"""
        assertEquals("updated", change(patch))
        assertEquals("答辩", row().title)
        assertEquals("会议室", row().content)
        assertEquals(at(16), row().dueAt)
        assertEquals(before, ReminderStore.get(db, unrelated))
        assertEquals(at(15, 50), rows().single { it.status == "scheduled" && it.label == "带资料" }.triggerAt)
        assertTrue(reviews.single().let { it.contains("16:00") && it.contains("15:50") && it.contains("14:50") })
        assertFalse(ReminderRecoveryStore.hasPending(db))
        val saved = rows()
        assertEquals("unavailable", change(patch))
        assertEquals(saved, rows())
        assertEquals(1, reviews.size)
    }

    @Test fun replacingAutomaticReminderWhileMovingDeadlineDoesNotResurrectIt() = runBlocking {
        val old = rows().single()
        assertEquals("updated", change("""{"start_time":"16:00","reminder_id":${old.id},"reminder_at":"${at(15,50)}"}"""))
        assertEquals(at(15, 50), rows().single { it.status == "scheduled" }.triggerAt)
        assertEquals("updated", change("""{"title":"已移动"}"""))
        assertEquals(1, rows().count { it.status == "scheduled" })
    }

    @Test fun changesDuringConsentInvalidateWholeBatchIncludingImplicitSingleTarget() = runBlocking {
        val item = row()
        val auto = rows().single()
        onReview = { fixed() }
        assertEquals("changed", change("""{"start_time":"16:00","reminder_at":"${at(15,50)}"}"""))
        assertEquals(item, row())
        assertEquals(auto, ReminderStore.get(db, auto.id))
        assertEquals(2, rows().size)
        assertFalse(ReminderRecoveryStore.hasPending(db))
    }

    @Test fun droppedEditOrNotificationPermissionPreventsAllWrites() = runBlocking {
        val old = fixed()
        val before = row() to rows()
        val patch = """{"title":"修改","reminder_id":$old,"reminder_at":"${at(14,30)}"}"""
        onReview = { policy.setEnabled(ChatCapability.EDIT, false) }
        assertTrue(runCatching { change(patch) }.exceptionOrNull() is AgentPermissionDenied)
        policy.setEnabled(ChatCapability.EDIT, true)
        onReview = { shadowOf(RuntimeEnvironment.getApplication()).denyPermissions(Manifest.permission.POST_NOTIFICATIONS) }
        assertEquals("permission_denied", change(patch))
        assertEquals(before, row() to rows())
        assertFalse(ReminderRecoveryStore.hasPending(db))
    }

    @Test fun invalidShapesAndConflictingOperationsNeverAskForApproval() = runBlocking {
        val old = fixed()
        val before = row() to rows()
        for (input in listOf(
            "{}", """{"unknown":1}""", """{"reminders":[]}""", """{"reminders":[null]}""",
            """{"reminders":[{"action":"create","minutes_before":"10"}]}""",
            """{"reminders":[{"action":"update","reminder_id":$old,"other":true}]}""",
            """{"reminders":[{"action":"update","reminder_id":$old}]}""",
            """{"reminders":[{"action":"create","minutes_before":20,"trigger_at":"${at(12)}"}]}""",
            """{"reminders":[{"action":"cancel","reminder_id":$old,"label":"wrong"}]}""",
            """{"reminders":[{"action":"cancel","reminder_id":$old},{"action":"update","reminder_id":$old,"minutes_before":20}]}""",
            """{"reminder_id":$old}""", """{"reminder_at":"2099-12-20T14:30","reminder_id":$old}""",
            """{"start_time":"12:00","clear_due":true}""", """{"event_id":1,"remove_from_event":true}"""
        )) assertEquals(input, "invalid_arguments", change(input))
        assertEquals(before, row() to rows())
        assertTrue(reviews.isEmpty())
    }

    @Test fun declinedCombinedRequestCannotReenterThroughTheOldToolName() = runBlocking {
        val old = fixed()
        val before = rows()
        allow = false
        assertEquals("declined", change("""{"title":"新标题","reminder_id":$old,"reminder_at":"${at(14,30)}"}"""))
        allow = true
        val result = catalog.dispatch("update_reminder", JSONObject().put("reminder_id", old).put("trigger_at", at(14, 30)))
        assertEquals("declined", result.getString("status"))
        assertEquals(1, reviews.size)
        assertEquals(before, rows())
    }

    @Test fun sqlFailureWhileAddingLastReminderRollsBackHistoryItemAndCancellations() = runBlocking {
        val old = fixed()
        val before = row() to rows()
        val history = graph.items.changeHistory(id)
        db.execSQL("""CREATE TRIGGER block_alarm BEFORE INSERT ON reminder
            WHEN NEW.label='fail' BEGIN SELECT RAISE(ABORT,'test only'); END""")
        val result = runCatching {
            change("""{"title":"答辩","reminders":[{"action":"cancel","reminder_id":$old},
                {"action":"create","trigger_at":"${at(14)}","label":"ok"},
                {"action":"create","trigger_at":"${at(13)}","label":"fail"}]}""")
        }
        assertTrue(result.exceptionOrNull() is SQLiteException)
        assertEquals(before, row() to rows())
        assertEquals(history, graph.items.changeHistory(id))
        assertFalse(ReminderRecoveryStore.hasPending(db))
    }

    @Test fun singleRecurringReminderChangeKeepsNextLocalTimeAndOriginalLabel() = runBlocking {
        val old = ReminderStore.create(db, id, ReminderStore.Spec(at(12), "每日", "FREQ=DAILY", "12:00"))
        assertEquals("unavailable", change("""{"reminders":[{"action":"cancel","reminder_id":$old}]}"""))
        assertTrue(reviews.isEmpty())
        assertEquals("scheduled", change("""{"reminders":[{"action":"update","reminder_id":$old,"scope":"this","label":"","trigger_at":"${at(11)}"}]}"""))
        val active = rows().filter { it.status == "scheduled" && it.explicit }
        assertEquals(2, active.size)
        assertNull(active.single { it.triggerAt == at(11) }.label)
        val next = active.single { it.recurrenceRule == "FREQ=DAILY" }
        assertEquals("每日", next.label)
        assertEquals(ScheduleTime.iso(day.plusDays(1).atTime(12, 0).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()), next.triggerAt)
    }

    @Test fun groupLookupAndExplicitRemovalKeepTheOtherFields() = runBlocking {
        val group = graph.events.createManual("课程设计", null, null, graph.clock.now())
        val groups = catalog.dispatch("query_schedule", JSONObject().put("group_keyword", "课程"))
            .getJSONArray("groups")
        assertEquals(group, groups.getJSONObject(0).getLong("event_id"))
        assertEquals("updated", change("""{"event_id":$group,"content":""}"""))
        assertEquals(group, row().eventId)
        assertNull(row().content)
        assertEquals("updated", change("""{"remove_from_event":true}"""))
        assertNull(row().eventId)
        assertEquals(at(15), row().dueAt)
    }
}
