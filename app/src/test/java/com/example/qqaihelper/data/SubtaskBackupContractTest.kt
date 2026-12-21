package com.example.qqaihelper.data

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.qqaihelper.reminder.ReminderStore
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SubtaskBackupContractTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val sourceName = "subtask-backup-source.db"
    private val targetName = "subtask-backup-target.db"
    private lateinit var source: ScheduleDbHelper
    private lateinit var target: ScheduleDbHelper

    @Before fun setUp() {
        context.deleteDatabase(sourceName)
        context.deleteDatabase(targetName)
        source = ScheduleDbHelper(context, sourceName)
        target = ScheduleDbHelper(context, targetName)
        source.writableDatabase
        target.writableDatabase
    }

    @After fun tearDown() {
        source.close()
        target.close()
        context.deleteDatabase(sourceName)
        context.deleteDatabase(targetName)
    }

    @Test fun backupRestorePreservesSubtaskOrderProgressAndReminderLinkage() {
        val now = System.currentTimeMillis()
        val items = ItemRepository(source)
        val parentId = items.create(task("Enrollment", now), now)
        val sourceTasks = SubtaskRepository(source)
        val childIds = checkNotNull(sourceTasks.createChildren(parentId, listOf(
            SubtaskRepository.NewChild(
                "Collect documents", null,
                listOf(ReminderStore.Spec(ScheduleTime.iso(now + 3_600_000L))),
            ),
            SubtaskRepository.NewChild("Submit application", now + 86_400_000L, emptyList()),
        ), now))
        items.setDone(childIds[0], true, now + 10)

        val archive = ByteArrayOutputStream().also {
            ApplicationBackup(context, source).export(it, setOf(BackupPart.ITEMS))
        }.toByteArray()
        val backup = ApplicationBackup(context, target)
        val preview = backup.preview(ByteArrayInputStream(archive), RestoreMode.REPLACE)
        backup.restore(ByteArrayInputStream(archive), RestoreMode.REPLACE, expected = preview)

        val restoredTasks = SubtaskRepository(target)
        assertEquals(childIds, restoredTasks.list(parentId).map(Item::id))
        assertEquals(2 to 1, restoredTasks.progress(parentId))
        assertEquals(parentId, requireNotNull(ItemRepository(target).get(childIds[0])).parentId)
        assertTrue(ReminderStore.list(target.readableDatabase, childIds[0]).any { it.explicit })
    }

    private fun task(title: String, now: Long) = Item(
        id = 0, eventId = null, type = ItemType.TASK, title = title, due = ScheduleTime.iso(now + 7 * DAY_MS),
        dueInferred = false, dueRaw = null, nextOccurrence = null, rrule = null, done = false, content = null,
        sourceItems = null, mergedInto = null, deletedAt = null, sourceApp = null, sourceSender = null,
        importance = null, aiCreated = false, createdAt = ScheduleTime.iso(now), updatedAt = null,
    )

    private companion object { const val DAY_MS = 86_400_000L }
}
