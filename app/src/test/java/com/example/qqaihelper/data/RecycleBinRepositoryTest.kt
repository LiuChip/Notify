package com.example.qqaihelper.data

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.qqaihelper.reminder.ReminderStore
import java.time.Instant
import java.util.concurrent.TimeUnit
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class RecycleBinRepositoryTest {
    private lateinit var context: Context
    private lateinit var graph: AppGraph
    private val repo get() = graph.recycleBin

    @Before fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        context.deleteDatabase(ScheduleDbHelper.DATABASE_NAME)
        graph = AppGraph(context)
    }

    @After fun tearDown() {
        graph.close()
        com.example.qqaihelper.HomeActivity.resetGraphForTests()
        context.deleteDatabase(ScheduleDbHelper.DATABASE_NAME)
    }

    @Test fun listShowsOnlyDeletedItemsNewestFirst() {
        val now = Instant.parse("2030-01-10T12:00:00Z").toEpochMilli()
        val first = createItem("First", now)
        val second = createItem("Second", now)
        val alive = createItem("Still here", now)
        graph.items.softDelete(first, now + 1_000)
        graph.items.softDelete(second, now + 2_000)

        assertEquals(listOf(second, first), repo.list().map { it.id })
        assertNull(graph.items.get(alive)?.deletedAt)
    }

    @Test fun restoreReactivatesOwningEventAndRebuildsAutomaticReminder() {
        val now = Instant.parse("2030-01-10T12:00:00Z").toEpochMilli()
        val eventId = graph.events.create(
            Event(0, "Project review", null, "active", null, null, null, ScheduleTime.iso(now), null),
            now
        )
        val due = ScheduleTime.iso(now + TimeUnit.DAYS.toMillis(2))
        val itemId = graph.items.create(
            item("Prepare review", now, eventId).copy(
                type = ItemType.TASK,
                due = due,
                dueAt = due,
                content = "Bring the updated schedule"
            ),
            now
        )
        assertTrue(ReminderStore.list(graph.helper.readableDatabase, itemId).any { it.status == "scheduled" })

        graph.items.softDelete(itemId, now + 1_000)
        assertEquals("archived", graph.events.get(eventId)?.status)
        assertTrue(ReminderStore.list(graph.helper.readableDatabase, itemId).isEmpty())

        assertTrue(repo.restore(itemId, now + 2_000))

        val restored = requireNotNull(graph.items.get(itemId))
        assertNull(restored.deletedAt)
        assertEquals(eventId, restored.eventId)
        assertEquals("active", graph.events.get(eventId)?.status)
        val reminder = ReminderStore.list(graph.helper.readableDatabase, itemId).single()
        assertEquals("scheduled", reminder.status)
        assertEquals(due, reminder.triggerAt)
        assertTrue(repo.list().isEmpty())
    }

    @Test fun permanentDeleteOnlyPurgesDeletedRows() {
        val now = Instant.parse("2030-01-10T12:00:00Z").toEpochMilli()
        val deleted = createItem("Remove forever", now)
        val alive = createItem("Keep this", now)
        graph.items.softDelete(deleted, now + 1_000)

        assertFalse(repo.purge(alive))
        assertTrue(repo.purge(deleted))
        assertNull(graph.items.get(deleted))
        assertEquals("Keep this", graph.items.get(alive)?.title)
    }

    @Test fun cleanupRemovesOnlyRowsPastRetentionCutoff() {
        val now = Instant.parse("2030-01-10T12:00:00Z").toEpochMilli()
        val old = createItem("Expired", now)
        val atBoundary = createItem("At boundary", now)
        val recent = createItem("Recent", now)
        val alive = createItem("Active", now)
        val retention = TimeUnit.DAYS.toMillis(30)
        graph.items.softDelete(old, now - retention - 1)
        graph.items.softDelete(atBoundary, now - retention)
        graph.items.softDelete(recent, now - 1)

        assertEquals(1, repo.cleanup(now, retentionDays = 30))
        assertNull(graph.items.get(old))
        assertTrue(repo.list().map { it.id }.toSet().containsAll(setOf(atBoundary, recent)))
        assertNull(graph.items.get(alive)?.deletedAt)
    }

    private fun createItem(title: String, now: Long, eventId: Long? = null): Long = graph.items.create(
        item(title, now, eventId),
        now
    )

    private fun item(title: String, now: Long, eventId: Long? = null) = Item(
        id = 0,
        eventId = eventId,
        type = ItemType.SCHEDULE,
        title = title,
        due = ScheduleTime.iso(now + TimeUnit.DAYS.toMillis(1)),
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
        updatedAt = null
    )
}
