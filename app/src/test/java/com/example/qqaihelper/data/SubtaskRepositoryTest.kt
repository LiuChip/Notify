package com.example.qqaihelper.data

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.qqaihelper.reminder.ReminderStore
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SubtaskRepositoryTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val databaseName = "subtask-test.db"
    private lateinit var helper: ScheduleDbHelper
    private lateinit var items: ItemRepository
    private lateinit var subtasks: SubtaskRepository
    private val now = 1_800_000_000_000L

    @Before fun setUp() {
        context.deleteDatabase(databaseName)
        helper = ScheduleDbHelper(context, databaseName)
        helper.writableDatabase
        items = ItemRepository(helper)
        subtasks = SubtaskRepository(helper)
    }

    @After fun tearDown() {
        helper.close()
        context.deleteDatabase(databaseName)
    }

    @Test fun attachReorderProgressAndDeletePreserveHierarchy() {
        val parent = createTask("Prepare application")
        val first = createTask("Gather documents")
        val second = createTask("Review materials")

        assertTrue(subtasks.attach(first, parent, 0, now))
        assertTrue(subtasks.attach(second, parent, 0, now + 1))
        assertEquals(listOf(second, first), subtasks.list(parent).map { it.id })
        assertEquals(2 to 0, subtasks.progress(parent))

        assertTrue(subtasks.reorder(parent, listOf(first, second), now + 2))
        assertEquals(listOf(first, second), subtasks.list(parent).map { it.id })
        items.setDone(second, true, now + 3)
        assertEquals(2 to 1, subtasks.progress(parent))

        assertFalse(subtasks.delete(parent + 100, first, now + 4))
        assertTrue(subtasks.delete(parent, first, now + 4))
        assertEquals(listOf(second), subtasks.list(parent).map { it.id })
        assertEquals(1 to 1, subtasks.progress(parent))

        assertTrue(items.restore(first, now + 5))
        assertEquals(listOf(first, second), subtasks.list(parent).map { it.id })
        assertEquals(parent, requireNotNull(items.get(first)).parentId)
    }

    @Test fun rejectsInvalidAttachmentsAndIncompleteOrDuplicateOrders() {
        val parent = createTask("Prepare application")
        val child = createTask("Gather documents")
        val memo = items.create(task("Reference note", ItemType.MEMO), now)
        assertFalse(subtasks.attach(parent, parent, 0, now))
        assertFalse(subtasks.attach(memo, parent, 0, now))
        assertFalse(subtasks.attach(child, parent, 1, now))
        assertTrue(subtasks.attach(child, parent, 0, now))
        assertFalse(subtasks.reorder(parent, listOf(child, child), now + 1))
        assertFalse(subtasks.reorder(parent, emptyList(), now + 1))
        assertEquals(listOf(child), subtasks.list(parent).map { it.id })
        assertEquals(0 to 0, subtasks.progress(parent + 500))
    }

    @Test fun confirmedChildrenPersistOnlySelectedParentDeadlineAndReminders() {
        val futureDeadline = now + DAY_MS * 4
        val reminderAt = now + DAY_MS
        val parent = items.create(
            task("Prepare application").copy(dueAt = ScheduleTime.iso(futureDeadline), due = ScheduleTime.iso(futureDeadline)),
            now,
            listOf(ReminderStore.Spec(ScheduleTime.iso(reminderAt), recurrenceRule = "FREQ=DAILY", localTime = "09:00")),
        )
        val created = subtasks.createChildren(parent, listOf(
            SubtaskRepository.NewChild("Collect forms", futureDeadline, ReminderStore.list(helper.readableDatabase, parent)
                .filter { it.explicit }.map { ReminderStore.Spec(it.triggerAt, it.label, it.recurrenceRule, it.localTime) }),
            SubtaskRepository.NewChild("Independent reminder", null, listOf(
                ReminderStore.Spec(ScheduleTime.iso(reminderAt + 1), "Review", "FREQ=WEEKLY;BYDAY=MO", "10:30")
            )),
        ), now + 10) ?: error("valid parent must accept a confirmed proposal")
        assertEquals(2, created.size)
        val first = requireNotNull(items.get(created[0]))
        assertEquals(parent, first.parentId)
        assertEquals(futureDeadline, ScheduleTime.epoch(requireNotNull(first.dueAt)))
        assertEquals("FREQ=DAILY", ReminderStore.list(helper.readableDatabase, first.id).single { it.explicit }.recurrenceRule)
        val second = requireNotNull(items.get(created[1]))
        assertEquals(parent, second.parentId)
        assertEquals(null, second.dueAt)
        assertEquals("FREQ=WEEKLY;BYDAY=MO", ReminderStore.list(helper.readableDatabase, second.id).single { it.explicit }.recurrenceRule)
        assertEquals(2 to 0, subtasks.progress(parent))
    }

    @Test fun undatedChildWithoutExplicitReminderRejectsEntireConfirmedProposal() {
        val parent = createTask("Prepare application")
        val before = helper.readableDatabase.rawQuery("SELECT COUNT(*) FROM item", null).use { it.moveToFirst(); it.getInt(0) }
        val error = runCatching {
            subtasks.createChildren(parent, listOf(
                SubtaskRepository.NewChild("Valid dated step", now + DAY_MS, emptyList()),
                SubtaskRepository.NewChild("Invalid undated step", null, emptyList()),
            ), now + 1)
        }.exceptionOrNull()
        assertTrue(error is IllegalArgumentException)
        assertEquals(0, subtasks.progress(parent).first)
        val after = helper.readableDatabase.rawQuery("SELECT COUNT(*) FROM item", null).use { it.moveToFirst(); it.getInt(0) }
        assertEquals(before, after)
    }

    private fun createTask(title: String): Long = items.create(task(title), now)

    private fun task(title: String, type: ItemType = ItemType.TASK): Item {
        val timestamp = ScheduleTime.iso(now + DAY_MS)
        return Item(
            id = 0,
            eventId = null,
            type = type,
            title = title,
            due = timestamp,
            dueInferred = false,
            dueRaw = null,
            nextOccurrence = null,
            rrule = null,
            done = false,
            content = null,
            sourceItems = null,
            mergedInto = null,
            deletedAt = null,
            sourceApp = null,
            sourceSender = null,
            importance = null,
            aiCreated = false,
            createdAt = ScheduleTime.iso(now),
            updatedAt = ScheduleTime.iso(now),
            dueAt = timestamp,
        )
    }

    private companion object { const val DAY_MS = 86_400_000L }
}
