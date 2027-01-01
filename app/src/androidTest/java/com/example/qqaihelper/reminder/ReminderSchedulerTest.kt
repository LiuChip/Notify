package com.example.qqaihelper.reminder

import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.example.qqaihelper.HomeActivity
import com.example.qqaihelper.agent.ChatCapabilities
import com.example.qqaihelper.agent.ChatCapability
import com.example.qqaihelper.agent.ChatToolPolicy
import com.example.qqaihelper.agent.ChatWorkspace
import com.example.qqaihelper.agent.ToolCatalog
import com.example.qqaihelper.data.Item
import com.example.qqaihelper.data.ItemType
import com.example.qqaihelper.data.ScheduleTime
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assume.assumeTrue
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ReminderSchedulerTest {
    private lateinit var context: Context
    private val itemIds = mutableListOf<Long>()

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
    }

    @After
    fun tearDown() {
        val graph = com.example.qqaihelper.HomeActivity.graphFor(context)
        itemIds.forEach { id ->
            graph.items.softDelete(id, System.currentTimeMillis())
            ReminderScheduler(context).reconcile(id)
        }
    }

    @Test
    fun futureTaskSchedulesPendingAlarm() {
        val scheduler = ReminderScheduler(context)

        scheduler.sync(item(type = ItemType.TASK, dueEpoch = System.currentTimeMillis() + DAY))

        assertNotNull("AlarmManager must retain a matching future reminder", pendingAlarm())
    }

    @Test
    fun chatReplacementDeliversOnceAndTheOriginalReminderStaysCancelled() = runBlocking {
        assumeTrue(context.packageName == "com.github.liuchip.notify.automation")
        assumeTrue(ReminderNotifier.canNotify(context))
        val graph = HomeActivity.graphFor(context)
        val db = graph.helper.writableDatabase
        val policy = ChatToolPolicy(context)
        val previous = listOf(ChatCapability.EDIT, ChatCapability.REMINDERS).associateWith { policy.enabled(it) }
        val workspace = ChatWorkspace(context, UUID.randomUUID().toString())
        val notifications = context.getSystemService(NotificationManager::class.java)
        val scheduler = ReminderScheduler(context)
        val meeting = item(ItemType.SCHEDULE, System.currentTimeMillis() + DAY)
        val notificationId = meeting.id.hashCode()
        fun visible() = notifications.activeNotifications.any { it.id == notificationId }
        try {
            previous.keys.forEach { policy.setEnabled(it, true) }
            var confirmations = 0
            val catalog = ToolCatalog.chat(ChatCapabilities(graph, workspace, policy) { _, _ ->
                confirmations++
                true
            }.tools(), policy)
            val now = System.currentTimeMillis()
            val originalAt = now + 15_000
            val oldId = ReminderStore.create(db, meeting.id, ReminderStore.Spec(ScheduleTime.iso(originalAt), "Prepare"))
            assumeTrue(scheduler.reconcileReminder(oldId) == ReminderScheduler.Result.EXACT)
            val result = catalog.dispatch("update_schedule", JSONObject()
                .put("item_id", meeting.id).put("reminder_id", oldId)
                .put("reminder_at", ScheduleTime.iso(now + 7_000)))
            assertEquals("scheduled", result.getString("status"))
            assertEquals(1, confirmations)
            val newId = result.getLong("reminder_id")
            assertEquals("canceled", ReminderStore.get(db, oldId)?.status)
            assertEquals(meeting.due, graph.items.get(meeting.id)?.due)
            withTimeout(14_000) { while (!visible()) delay(150) }
            assertEquals("delivered", ReminderStore.get(db, newId)?.status)
            assertEquals("Prepare", ReminderStore.get(db, newId)?.label)
            notifications.cancel(notificationId)
            delay((originalAt + 2_000 - System.currentTimeMillis()).coerceAtLeast(0))
            assertEquals(false, visible())
            assertEquals("canceled", ReminderStore.get(db, oldId)?.status)
        } finally {
            previous.forEach { (group, enabled) -> policy.setEnabled(group, enabled) }
            notifications.cancel(notificationId)
            scheduler.cancel(meeting.id)
            workspace.clear()
        }
    }

    @Test
    fun pastDueDoesNotScheduleAlarm() {
        ReminderScheduler(context).sync(
            item(type = ItemType.TASK, dueEpoch = System.currentTimeMillis() - DAY)
        )

        assertNull("past due must not schedule", pendingAlarm())
    }

    @Test
    fun cancelRemovesScheduledAlarm() {
        val scheduler = ReminderScheduler(context)
        scheduler.sync(item(type = ItemType.TASK, dueEpoch = System.currentTimeMillis() + DAY))
        assertNotNull(pendingAlarm())

        scheduler.cancel(itemIds.last())

        assertNull("cancel must remove the AlarmManager PendingIntent", pendingAlarm())
    }

    @Test
    fun doneTaskDoesNotScheduleAlarm() {
        val scheduler = ReminderScheduler(context)
        val done = item(type = ItemType.TASK, dueEpoch = System.currentTimeMillis() + DAY, done = true)

        scheduler.sync(done)

        assertNull("done task must not schedule", pendingAlarm())
    }

    @Test
    fun memoDoesNotScheduleAlarm() {
        ReminderScheduler(context).sync(
            item(type = ItemType.MEMO, dueEpoch = System.currentTimeMillis() + DAY)
        )

        assertNull("only tasks have reminders", pendingAlarm())
    }

    private fun pendingAlarm(): PendingIntent? = PendingIntent.getBroadcast(
        context,
        itemIds.last().hashCode(),
        reminderIntent(itemIds.last()),
        PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE
    )

    private fun reminderIntent(itemId: Long): Intent =
        Intent(ReminderScheduler.ACTION_REMINDER)
            .setPackage(context.packageName)
            .setClass(context, ReminderReceiver::class.java)
            .setData(android.net.Uri.parse("notify://deadline/$itemId"))

    private fun item(type: ItemType, dueEpoch: Long, done: Boolean = false): Item {
        val item = Item(
        id = 0,
        eventId = null,
        type = type,
        title = "提交作业",
        due = com.example.qqaihelper.data.ScheduleTime.iso(dueEpoch),
        dueInferred = false,
        dueRaw = null,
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
        createdAt = "2026-01-01T00:00:00.000Z",
        updatedAt = null
        )
        val id = com.example.qqaihelper.HomeActivity.graphFor(context).items.create(item, System.currentTimeMillis())
        itemIds += id
        return item.copy(id = id)
    }

    private companion object {
        val DAY: Long = TimeUnit.DAYS.toMillis(1)
    }
}
