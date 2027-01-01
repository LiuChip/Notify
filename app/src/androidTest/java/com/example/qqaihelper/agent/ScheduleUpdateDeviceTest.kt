package com.example.qqaihelper.agent

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.example.qqaihelper.HomeActivity
import com.example.qqaihelper.data.Item
import com.example.qqaihelper.data.ItemType
import com.example.qqaihelper.data.ScheduleDbHelper
import com.example.qqaihelper.data.ScheduleTime
import com.example.qqaihelper.reminder.ReminderNotifier
import com.example.qqaihelper.reminder.ReminderReceiver
import com.example.qqaihelper.reminder.ReminderScheduler
import com.example.qqaihelper.reminder.ReminderStore
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** Exercise the model-facing tool against SQLite, AlarmManager and the actual receiver. */
@RunWith(AndroidJUnit4::class)
class ScheduleUpdateDeviceTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val automation get() = context.packageName == "com.github.liuchip.notify.automation"
    private val graph by lazy { HomeActivity.graphFor(context) }
    private val db get() = graph.helper.writableDatabase
    private val scheduler by lazy { ReminderScheduler(context) }
    private val notifications get() = context.getSystemService(NotificationManager::class.java)
    private val policy by lazy { ChatToolPolicy(context) }
    private val workspace by lazy { ChatWorkspace(context, UUID.randomUUID().toString()) }
    private val zone = ZoneId.systemDefault()
    private val day = LocalDate.now(zone).plusDays(7)
    private val approvals = mutableListOf<String>()
    private var previous = emptyMap<ChatCapability, Boolean>()
    private var allow = true
    private val catalog by lazy {
        ToolCatalog.chat(ChatCapabilities(graph, workspace, policy) { _, summary ->
            approvals.add(summary)
            allow
        }.tools(), policy)
    }
    private var itemId = 0L

    @Before fun setup() {
        assumeTrue(automation)
        resetDatabase()
        previous = listOf(ChatCapability.EDIT, ChatCapability.REMINDERS).associateWith(policy::enabled)
        previous.keys.forEach { policy.setEnabled(it, true) }
        assumeTrue(ReminderNotifier.canNotify(context))
    }

    @After fun cleanup() {
        if (!automation) return
        if (itemId != 0L) {
            scheduler.cancel(itemId)
            notifications.cancel(itemId.hashCode())
        }
        previous.forEach { (group, enabled) -> policy.setEnabled(group, enabled) }
        workspace.clear()
        resetDatabase()
    }

    private fun resetDatabase() {
        HomeActivity.resetGraphForTests()
        context.deleteDatabase(ScheduleDbHelper.DATABASE_NAME)
    }

    private fun at(hour: Int, minute: Int) =
        ScheduleTime.iso(day.atTime(hour, minute).atZone(zone).toInstant().toEpochMilli())

    private fun meeting(vararg reminders: ReminderStore.Spec) {
        val now = System.currentTimeMillis()
        val item = Item(
            id = 0, type = ItemType.SCHEDULE, eventId = null, title = "答辩会议",
            due = at(15, 0), dueInferred = false, dueRaw = null, rrule = null, nextOccurrence = null,
            done = false, content = "会议室 A", sourceItems = null, mergedInto = null, deletedAt = null,
            sourceApp = null, sourceSender = null, importance = null, aiCreated = false,
            createdAt = ScheduleTime.iso(now), updatedAt = null,
        )
        itemId = graph.items.create(item, now, reminders.toList())
        scheduler.reconcile(itemId)
    }

    private fun rows() = ReminderStore.list(db, itemId)

    private fun pending(row: ReminderStore.Reminder): PendingIntent? {
        val target = if (row.explicit) "reminder/${row.id}" else "deadline/${row.itemId}"
        return PendingIntent.getBroadcast(
            context, if (row.explicit) row.requestCode else row.itemId.hashCode(),
            Intent(context, ReminderReceiver::class.java).setPackage(context.packageName)
                .setAction(ReminderScheduler.ACTION_REMINDER).setData(Uri.parse("notify://$target")),
            PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private suspend fun update(payload: JSONObject): String =
        catalog.dispatch("update_schedule", payload.put("item_id", itemId)).getString("status")

    @Test fun movingThenEditingSeveralRemindersUsesTheNewDeadlineAndOneApproval() = runBlocking {
        meeting(ReminderStore.Spec(at(14, 50), "准备材料"), ReminderStore.Spec(at(14, 0), "旧提示"))
        val fixed = rows().single { it.label == "准备材料" }
        val obsolete = rows().single { it.label == "旧提示" }
        assertNotNull(pending(fixed))
        assertNotNull(pending(obsolete))
        assertEquals("updated", update(JSONObject().put("start_time", "15:30")))
        assertEquals(at(15, 30), graph.items.get(itemId)?.dueAt)
        assertEquals(fixed, ReminderStore.get(db, fixed.id))
        assertNotNull(pending(fixed))
        assertEquals(1, approvals.size)
        approvals.clear()

        val changes = JSONArray()
            .put(JSONObject().put("action", "update").put("reminder_id", fixed.id).put("minutes_before", 10))
            .put(JSONObject().put("action", "cancel").put("reminder_id", obsolete.id))
            .put(JSONObject().put("action", "create").put("trigger_at", at(15, 15)).put("label", "布置会场"))
        val request = JSONObject().put("start_time", "16:00").put("title", "答辩复审").put("reminders", changes)
        assertEquals("updated", update(request))
        val summary = approvals.single()
        assertTrue(summary.contains("答辩复审"))
        assertTrue(summary.contains("布置会场"))
        val item = checkNotNull(graph.items.get(itemId))
        assertEquals("答辩复审", item.title)
        assertEquals("会议室 A", item.content)
        assertEquals(at(16, 0), item.dueAt)
        for (old in listOf(fixed, obsolete)) {
            assertEquals("canceled", ReminderStore.get(db, old.id)?.status)
            assertNull(pending(old))
        }
        val saved = rows()
        val active = saved.filter { it.status == "scheduled" }
        assertEquals(2, active.count { it.explicit })
        assertEquals(at(15, 50), active.single { it.label == "准备材料" }.triggerAt)
        assertEquals(at(15, 15), active.single { it.label == "布置会场" }.triggerAt)
        assertEquals(at(16, 0), active.single { !it.explicit }.triggerAt)
        active.forEach { assertNotNull(pending(it)) }

        // The original references are now stale. Replaying the entire request cannot
        // re-apply its create operation or replace a different reminder.
        update(request)
        assertEquals(1, approvals.size)
        assertEquals(saved, rows())
        assertEquals(item, graph.items.get(itemId))
    }

    @Test fun decliningACombinedUpdateLeavesTheItemHistoryAndAlarmsIntact() = runBlocking {
        meeting(ReminderStore.Spec(at(14, 50), "准备材料"))
        val before = graph.items.get(itemId)
        val history = graph.items.changeHistory(itemId)
        val original = rows()
        val alarms = original.map { checkNotNull(pending(it)) }
        val change = JSONObject().put("action", "cancel").put("reminder_id", original.single { it.explicit }.id)
        allow = false
        val request = JSONObject().put("start_time", "16:00").put("reminders", JSONArray().put(change))
        assertEquals("declined", update(request))
        assertEquals(1, approvals.size)
        assertEquals(before, graph.items.get(itemId))
        assertEquals(history, graph.items.changeHistory(itemId))
        assertEquals(original, rows())
        assertEquals(alarms, rows().map(::pending))
    }

    @Test fun replayingACreateDoesNotAddAnotherAlarm() = runBlocking {
        meeting()
        val create = JSONObject().put("action", "create").put("trigger_at", at(14, 50)).put("label", "带上讲稿")
        val request = JSONObject().put("reminders", JSONArray().put(create))
        assertEquals("scheduled", update(request))
        val saved = rows()
        val alarm = checkNotNull(pending(saved.single { it.explicit }))
        update(request)
        assertEquals(1, approvals.size)
        assertEquals(saved, rows())
        assertEquals(alarm, pending(rows().single { it.explicit }))
    }

    @Test fun combinedReplacementPostsOnceAndTheOldTimeStaysSilent() = runBlocking {
        meeting()
        val now = System.currentTimeMillis()
        val oldTime = now + 15_000
        val oldId = ReminderStore.create(db, itemId, ReminderStore.Spec(ScheduleTime.iso(oldTime), "旧提醒"))
        assumeTrue(scheduler.reconcileReminder(oldId) == ReminderScheduler.Result.EXACT)
        val old = checkNotNull(ReminderStore.get(db, oldId))
        assertNotNull(pending(old))
        val change = JSONObject().put("action", "update").put("reminder_id", oldId)
            .put("trigger_at", ScheduleTime.iso(now + 7_000)).put("label", "新提醒")
        val request = JSONObject().put("title", "会议改名").put("reminders", JSONArray().put(change))
        assertEquals("updated", update(request))
        assertEquals(1, approvals.size)
        assertNull(pending(old))
        val replacement = rows().single { it.explicit && it.status == "scheduled" }
        assertNotNull(pending(replacement))
        fun visible() = notifications.activeNotifications.singleOrNull {
            it.id == itemId.hashCode() && it.notification.channelId == ReminderNotifier.CHANNEL_ID
        }?.notification
        withTimeout(14_000) { while (visible() == null) delay(100) }
        val notification = checkNotNull(visible())
        assertEquals("会议改名", notification.extras.getCharSequence(Notification.EXTRA_TITLE).toString())
        assertEquals("新提醒", notification.extras.getCharSequence(Notification.EXTRA_TEXT).toString())
        assertEquals("delivered", ReminderStore.get(db, replacement.id)?.status)
        notifications.cancel(itemId.hashCode())
        delay((oldTime + 2_000 - System.currentTimeMillis()).coerceAtLeast(0))
        assertNull(visible())
        assertEquals("canceled", ReminderStore.get(db, oldId)?.status)
        assertEquals(1, rows().count { it.status == "delivered" })
    }
}
