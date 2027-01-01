package com.example.qqaihelper.reminder

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import com.example.qqaihelper.HomeActivity
import com.example.qqaihelper.data.AppGraph
import com.example.qqaihelper.data.Item
import com.example.qqaihelper.data.ItemType
import com.example.qqaihelper.data.ScheduleDbHelper
import com.example.qqaihelper.data.ScheduleTime
import com.example.qqaihelper.data.SqliteBackup
import com.example.qqaihelper.data.inTransaction
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.time.ZoneId
import java.util.concurrent.TimeUnit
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
class ReminderLifecycleTest {
    private lateinit var context: Context
    private lateinit var graph: AppGraph
    private val db get() = graph.helper.writableDatabase
    private val now = System.currentTimeMillis()
    private val day = TimeUnit.DAYS.toMillis(1)
    private val due = ScheduleTime.iso(now + day * 3)

    @Before fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        HomeActivity.resetGraphForTests()
        context.deleteDatabase(ScheduleDbHelper.DATABASE_NAME)
        graph = HomeActivity.graphFor(context)
    }

    @After fun cleanUp() {
        ReminderStore.list(db).map { it.itemId }.distinct().forEach(ReminderScheduler(context)::cancel)
        HomeActivity.resetGraphForTests()
        context.deleteDatabase(ScheduleDbHelper.DATABASE_NAME)
    }

    private fun task(): Long = graph.items.create(
        Item(
            id = 0, eventId = null, type = ItemType.TASK, title = "Task", due = due,
            dueInferred = false, dueRaw = null, nextOccurrence = null, rrule = null,
            done = false, content = null, sourceItems = null, mergedInto = null,
            deletedAt = null, sourceApp = null, sourceSender = null, importance = null,
            aiCreated = false, createdAt = ScheduleTime.iso(now), updatedAt = null,
        ), now, listOf(ReminderStore.Spec(ScheduleTime.iso(now + day), label = "Prepare"))
    )

    private fun alarm(row: ReminderStore.Reminder): PendingIntent? {
        val uri = if (row.explicit) "notify://reminder/${row.id}" else "notify://deadline/${row.itemId}"
        return PendingIntent.getBroadcast(
            context, if (row.explicit) row.requestCode else row.itemId.hashCode(),
            Intent(context, ReminderReceiver::class.java).setPackage(context.packageName)
                .setAction(ReminderScheduler.ACTION_REMINDER).setData(Uri.parse(uri)),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_NO_CREATE
        )
    }

    @Test fun retryOnlyReconcilesTheChosenItemAndDoesNotRepeatAnAlreadyDeliveredAlarm() {
        val first = task()
        val other = task()
        val rows = ReminderStore.list(db, first)
        val custom = rows.single { it.explicit }
        val scheduler = ReminderScheduler(context)
        db.inTransaction { ReminderRecoveryStore.recordRestore(db, setOf(first, other)) }
        // Simulate process interruption after AlarmManager accepted the installs but before
        // the queue entry was acknowledged. Both original reminders must keep their identities.
        db.execSQL("""CREATE TRIGGER reject_ack BEFORE DELETE ON reminder_recovery
            BEGIN SELECT RAISE(ABORT, 'retry later'); END""")
        val attempt = scheduler.reconcileChange(db, first)
        assertEquals(true, attempt.pending)
        assertEquals(rows.map { it.id }.toSet(), attempt.results.keys)
        assertEquals(listOf(first, other), ReminderRecoveryStore.pendingItems(db).map { it.id })
        db.execSQL("DROP TRIGGER reject_ack")
        assertEquals(true, ReminderRecoveryWorker.drain(context, graph.helper, first))
        assertEquals(listOf(other), ReminderRecoveryStore.pendingItems(db).map { it.id })
        assertEquals(rows, ReminderStore.list(db, first))
        rows.forEach { assertNotNull(alarm(it)) }
        ReminderStore.list(db, other).forEach { assertNull(alarm(it)) }
        val at = ScheduleTime.epoch(custom.triggerAt)
        val zone = ZoneId.systemDefault()
        assertNotNull(ReminderStore.consumeDue(db, custom.id, at, at, zone, first))
        db.inTransaction { ReminderRecoveryStore.recordRestore(db, setOf(first)) }
        assertEquals(true, ReminderRecoveryWorker.drain(context, graph.helper, first))
        assertNull(ReminderStore.consumeDue(db, custom.id, at, at, zone, first))
        assertNull(alarm(custom))
    }

    @Test fun failedRetryFollowedByCancellationOrCompletionNeverRecreatesThoseAlarms() {
        val id = task()
        val rows = ReminderStore.list(db, id)
        val custom = rows.single { it.explicit }
        val auto = rows.single { !it.explicit }
        val scheduler = ReminderScheduler(context)
        scheduler.reconcile(db, id)
        db.inTransaction { ReminderRecoveryStore.recordRestore(db, setOf(id)) }
        assertEquals(false, ReminderRecoveryStore.drain(db, id) { error("platform unavailable") })
        assertEquals(true, ReminderStore.cancel(db, custom.id))
        assertEquals(true, ReminderRecoveryWorker.drain(context, graph.helper, id))
        assertNull(alarm(custom))
        assertNotNull(alarm(auto))
        db.inTransaction { ReminderRecoveryStore.recordRestore(db, setOf(id)) }
        graph.items.setDone(id, true, now)
        assertEquals(true, ReminderRecoveryWorker.drain(context, graph.helper, id))
        rows.forEach { assertNull(alarm(it)) }
        assertEquals(false, ReminderRecoveryStore.hasPending(db))
    }

    @Test fun concurrentReplacementSurvivesAnOlderSingleItemRetry() {
        val id = task()
        val other = task()
        db.inTransaction { ReminderRecoveryStore.recordRestore(db, setOf(id, other)) }
        val attempted = mutableListOf<Long>()
        val complete = ReminderRecoveryStore.drain(db, id) { current ->
            attempted += current
            db.inTransaction { ReminderRecoveryStore.recordRestore(db, setOf(current)) }
        }
        assertEquals(false, complete)
        assertEquals(listOf(id), attempted)
        assertEquals(listOf(id, other), ReminderRecoveryStore.pendingItems(db).map { it.id })
        assertEquals(true, ReminderRecoveryStore.drain(db, id) { attempted += it })
        assertEquals(listOf(id, id), attempted)
        assertEquals(listOf(other), ReminderRecoveryStore.pendingItems(db).map { it.id })
    }

    @Test fun organizerRecoveryResumesAnEligiblePausedReminderWithoutDuplicatingIt() {
        val id = task()
        val custom = ReminderStore.list(db, id).single { it.explicit }
        db.beginTransaction()
        try {
            db.execSQL("UPDATE reminder SET status='paused' WHERE id=?", arrayOf(custom.id))
            ReminderRecoveryStore.recordRestore(db, setOf(id))
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        assertEquals(true, ReminderRecoveryWorker.drain(context, graph.helper))
        assertEquals(custom, ReminderStore.list(db, id).single { it.explicit })
        assertNotNull(alarm(custom))
        assertEquals(false, ReminderRecoveryStore.hasPending(db))
    }

    @Test fun deletingAndRestoringReconcilesBothKindsOfAlarm() {
        val itemId = task()
        val scheduler = ReminderScheduler(context)
        val rows = ReminderStore.list(db, itemId)
        val custom = rows.single { it.explicit }
        scheduler.reconcile(db, itemId)
        rows.forEach { assertNotNull(alarm(it)) }
        graph.items.softDelete(itemId, now)
        scheduler.reconcile(db, itemId)
        rows.forEach { assertNull(alarm(it)) }
        assertEquals("paused", ReminderStore.get(db, custom.id)?.status)
        graph.items.restore(itemId, now + 100)
        scheduler.reconcile(db, itemId)
        rows.forEach { assertNotNull(alarm(it)) }
        assertEquals(custom, ReminderStore.get(db, custom.id))
        graph.items.setDone(itemId, true, now + 200)
        scheduler.reconcile(db, itemId)
        rows.forEach { assertNull(alarm(it)) }
    }

    @Test fun restoringBackupPreservesCancellationsAndPausedCustomRows() {
        val itemId = task()
        val auto = ReminderStore.list(db, itemId).single { !it.explicit }
        ReminderStore.cancel(db, auto.id)
        graph.items.update(requireNotNull(graph.items.get(itemId)).copy(title = "New title"), now)
        graph.items.softDelete(itemId, now)
        val archive = ByteArrayOutputStream().also { SqliteBackup(context, graph.helper).export(it) }
        SqliteBackup(context, graph.helper).restore(ByteArrayInputStream(archive.toByteArray()))
        val restored = ReminderStore.list(db, itemId)
        assertEquals("paused", restored.single { it.explicit }.status)
        assertEquals("canceled", restored.single { !it.explicit }.status)
        graph.items.restore(itemId, now + 100)
        assertEquals("scheduled", ReminderStore.list(db, itemId).single { it.explicit }.status)
        assertNull(ReminderStore.currentTrigger(db, itemId))
    }

    @Test fun snoozeUsesDeliveredIdentityAndPreservesDeadlineAndOtherAlarms() {
        val itemId = task()
        val custom = ReminderStore.list(db, itemId).single { it.explicit }
        val trigger = ScheduleTime.epoch(custom.triggerAt)
        val zone = ZoneId.systemDefault()
        assertNull(ReminderStore.snooze(db, itemId, custom.id, trigger, trigger))
        assertNull(ReminderStore.consumeDue(db, custom.id, trigger, trigger, zone, itemId + 1))
        assertNotNull(ReminderStore.consumeDue(db, custom.id, trigger, trigger, zone, itemId))
        val id = requireNotNull(ReminderStore.snooze(db, itemId, custom.id, trigger, trigger + 500))
        val snooze = requireNotNull(ReminderStore.get(db, id))
        assertEquals("Prepare", snooze.label)
        assertEquals(ScheduleTime.iso(trigger + 500 + TimeUnit.MINUTES.toMillis(10)), snooze.triggerAt)
        assertEquals(due, graph.items.get(itemId)?.dueAt)
        assertEquals(ScheduleTime.epoch(due), ReminderStore.currentTrigger(db, itemId))
        graph.items.setDone(itemId, true, trigger + 1000)
        assertNull(ReminderStore.snooze(db, itemId, custom.id, trigger, trigger + 2000))
    }

    @Test fun snoozingOneOccurrenceKeepsTheNextOccurrenceAndSkippedPausedDatesStaySilent() {
        val itemId = task()
        val zone = ZoneId.systemDefault()
        val time = "08:15"
        val rule = "FREQ=DAILY"
        val first = ReminderRecurrence.nextAfter(now, rule, time, zone)
        val recurring = ReminderStore.create(db, itemId, ReminderStore.Spec(
            ScheduleTime.iso(first), recurrenceRule = rule, localTime = time,
        ))
        assertNotNull(ReminderStore.consumeDue(db, recurring, first, first, zone, itemId))
        val next = ReminderStore.get(db, recurring)
        val delayed = requireNotNull(ReminderStore.snooze(db, itemId, recurring, first, first))
        assertEquals(next, ReminderStore.get(db, recurring))
        assertNull(ReminderStore.get(db, delayed)?.recurrenceRule)
        graph.items.softDelete(itemId, first + 1000)
        graph.items.restore(itemId, first + day * 3)
        assertEquals("expired", ReminderStore.get(db, delayed)?.status)
        assertEquals(ReminderRecurrence.nextIso(first + day * 3, rule, time, zone),
            ReminderStore.get(db, recurring)?.triggerAt)
    }
}
