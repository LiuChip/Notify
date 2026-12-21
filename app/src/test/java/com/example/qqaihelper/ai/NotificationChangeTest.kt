package com.example.qqaihelper.ai

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.qqaihelper.data.Action
import com.example.qqaihelper.data.AnalysisRequest
import com.example.qqaihelper.data.Clock
import com.example.qqaihelper.data.Decision
import com.example.qqaihelper.data.DraftRepository
import com.example.qqaihelper.data.EventRepository
import com.example.qqaihelper.data.InputSource
import com.example.qqaihelper.data.Item
import com.example.qqaihelper.data.ItemRepository
import com.example.qqaihelper.data.ItemType
import com.example.qqaihelper.data.NotificationChangeKind
import com.example.qqaihelper.data.ScheduleDbHelper
import com.example.qqaihelper.data.ScheduleTime
import com.example.qqaihelper.reminder.ReminderStore
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class NotificationChangeTest {
    private lateinit var context: Context
    private lateinit var helper: ScheduleDbHelper
    private lateinit var items: ItemRepository
    private lateinit var drafts: DraftRepository
    private lateinit var applier: DecisionApplier

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        context.deleteDatabase(DATABASE)
        helper = ScheduleDbHelper(context, DATABASE)
        helper.writableDatabase
        items = ItemRepository(helper)
        val events = EventRepository(helper)
        drafts = DraftRepository(helper)
        applier = DecisionApplier(
            itemRepository = items,
            eventRepository = events,
            draftRepository = drafts,
            helper = helper,
            clock = object : Clock { override fun now() = NOW },
            reminderSync = {},
        )
    }

    @After
    fun tearDown() {
        helper.close()
        context.deleteDatabase(DATABASE)
    }

    @Test
    fun supplementReplaceRescheduleAndCancelKeepAChangeHistory() {
        val originalDue = NOW + 2 * DAY
        val itemId = createItem("Project review", originalDue)

        applyChange(itemId, NotificationChangeKind.SUPPLEMENT, content = "Bring the updated slides")
        val supplemented = requireNotNull(items.get(itemId))
        assertEquals("Project review", supplemented.title)
        assertEquals("Initial details\n\nBring the updated slides", supplemented.content)
        assertEquals(ScheduleTime.iso(originalDue), supplemented.dueAt)

        val replacementDue = NOW + 4 * DAY
        applyChange(
            itemId,
            NotificationChangeKind.REPLACE,
            title = "Project review with design",
            content = "Use the new conference room",
            due = replacementDue,
        )
        val replaced = requireNotNull(items.get(itemId))
        assertEquals("Project review with design", replaced.title)
        assertEquals("Use the new conference room", replaced.content)
        assertEquals(ScheduleTime.iso(replacementDue), replaced.dueAt)

        val rescheduledDue = NOW + 5 * DAY
        applyChange(itemId, NotificationChangeKind.RESCHEDULE, due = rescheduledDue)
        assertEquals(ScheduleTime.iso(rescheduledDue), requireNotNull(items.get(itemId)).dueAt)

        applyChange(itemId, NotificationChangeKind.CANCEL)
        val canceled = requireNotNull(items.get(itemId))
        assertNotNull(canceled.deletedAt)
        assertEquals(0, items.queryEffective(NOW).count { it.id == itemId })

        val history = helper.readableDatabase.rawQuery(
            "SELECT action,source,actor,before_json,after_json FROM item_change_history WHERE item_id=? ORDER BY id",
            arrayOf(itemId.toString()),
        ).use { cursor ->
            buildList {
                while (cursor.moveToNext()) add(
                    HistoryRow(
                        cursor.getString(0),
                        if (cursor.isNull(1)) null else cursor.getString(1),
                        cursor.getString(2),
                        if (cursor.isNull(3)) null else cursor.getString(3),
                        cursor.getString(4),
                    )
                )
            }
        }
        assertEquals(
            listOf("created", "notification_supplement", "notification_replace", "notification_reschedule", "notification_cancel"),
            history.map { it.action },
        )
        val changedByNotification = history[1]
        assertEquals("com.chat.client", changedByNotification.source)
        assertEquals("notification", changedByNotification.actor)
        assertEquals("Initial details", JSONObject(changedByNotification.beforeJson!!).getString("content"))
        val after = JSONObject(changedByNotification.afterJson)
        assertEquals("Initial details\n\nBring the updated slides", after.getString("content"))
        assertEquals("com.chat.client", after.getString("changeSourceApp"))
        assertEquals("Morgan", after.getString("changeSourceSender"))
    }

    @Test
    fun reschedulingMovesExplicitReminderAndCancelsOldScheduledAlarms() {
        val oldDue = NOW + 3 * DAY
        val itemId = createItem("Dentist", oldDue)
        val explicitTrigger = oldDue - 60 * 60 * 1000L
        helper.writableDatabase.let { db ->
            ReminderStore.create(
                db,
                itemId,
                ReminderStore.Spec(ScheduleTime.iso(explicitTrigger), "Leave home"),
                701,
            )
        }

        val newDue = NOW + 6 * DAY
        applyChange(itemId, NotificationChangeKind.RESCHEDULE, due = newDue)

        val reminders = ReminderStore.list(helper.readableDatabase, itemId)
        assertEquals(2, reminders.count { it.status == "scheduled" })
        assertEquals(2, reminders.count { it.status == "canceled" })
        assertEquals(
            ScheduleTime.iso(newDue),
            reminders.single { !it.explicit && it.status == "scheduled" }.triggerAt,
        )
        val movedExplicit = reminders.single { it.explicit && it.status == "scheduled" }
        assertEquals(ScheduleTime.iso(newDue - 60 * 60 * 1000L), movedExplicit.triggerAt)
        assertEquals("Leave home", movedExplicit.label)
    }

    @Test
    fun ambiguousMissingTargetCreatesConfirmationDraftWithoutChangingItems() {
        val itemId = createItem("Existing plan", NOW + DAY)
        val result = applier.apply(
            request(),
            Decision(
                action = Action.UPDATE,
                targetEventId = null,
                confidence = 0.95,
                reason = "change requested but target is unclear",
                title = "Changed plan",
                dueText = null,
                type = null,
                content = null,
                dueRaw = null,
                targetItemId = null,
                changeKind = NotificationChangeKind.REPLACE,
            ),
            items.queryEffective(NOW),
        )

        assertEquals(itemId, requireNotNull(items.get(itemId)).id)
        assertEquals("Existing plan", requireNotNull(items.get(itemId)).title)
        assertNotNull(result.draftId)
        assertEquals(1, drafts.listPending().size)
    }

    @Test
    fun ordinaryNewMentionLeavesExistingItemActive() {
        val existingId = createItem("Project review", NOW + DAY)
        val result = applier.apply(
            request(),
            Decision(
                action = Action.CREATE,
                targetEventId = null,
                confidence = 0.95,
                reason = "separate item was mentioned",
                title = "Send the agenda",
                dueText = ScheduleTime.iso(NOW + 2 * DAY),
                type = ItemType.TASK,
                content = null,
                dueRaw = ScheduleTime.iso(NOW + 2 * DAY),
                changeKind = NotificationChangeKind.ADD,
            ),
            items.queryEffective(NOW),
        )

        assertEquals(1, result.itemIds.size)
        assertEquals("Project review", requireNotNull(items.get(existingId)).title)
        assertNull(items.get(existingId)?.deletedAt)
        assertEquals(2, items.queryEffective(NOW).size)
    }

    private fun createItem(title: String, due: Long): Long {
        val iso = ScheduleTime.iso(due)
        return items.create(
            Item(
                id = 0,
                eventId = null,
                type = ItemType.SCHEDULE,
                title = title,
                due = iso,
                dueInferred = false,
                dueRaw = null,
                nextOccurrence = null,
                rrule = null,
                done = false,
                content = "Initial details",
                sourceItems = null,
                mergedInto = null,
                deletedAt = null,
                sourceApp = "com.original.calendar",
                sourceSender = "Alex",
                importance = null,
                aiCreated = true,
                createdAt = ScheduleTime.iso(NOW - DAY),
                updatedAt = null,
                dueAt = iso,
            ),
            NOW,
        )
    }

    private fun applyChange(
        itemId: Long,
        kind: NotificationChangeKind,
        title: String? = null,
        content: String? = null,
        due: Long? = null,
    ) {
        val dueText = due?.let(ScheduleTime::iso)
        applier.apply(
            request(),
            Decision(
                action = Action.UPDATE,
                targetEventId = null,
                confidence = 0.95,
                reason = "notification described $kind",
                title = title,
                dueText = dueText,
                type = null,
                content = content,
                dueRaw = dueText,
                targetItemId = itemId,
                changeKind = kind,
            ),
            items.queryEffective(NOW),
        )
    }

    private fun request() = AnalysisRequest(
        source = InputSource.NOTIFICATION,
        rawContent = "Project update from Morgan",
        sourceApp = "com.chat.client",
        sourceSender = "Morgan",
        documentUri = null,
    )

    private data class HistoryRow(
        val action: String,
        val source: String?,
        val actor: String,
        val beforeJson: String?,
        val afterJson: String,
    )

    private companion object {
        const val DATABASE = "notification-change-test.db"
        const val NOW = 1_800_000_000_000L
        const val DAY = 86_400_000L
    }
}
