package com.example.qqaihelper.data

import android.content.Context
import android.content.ContentValues
import androidx.test.core.app.ApplicationProvider
import com.example.qqaihelper.agent.AgentRunStore
import com.example.qqaihelper.agent.AgentTranscriptStore
import com.example.qqaihelper.reminder.ReminderRecurrence
import com.example.qqaihelper.reminder.ReminderScheduler
import com.example.qqaihelper.reminder.ReminderStore
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ReminderDomainPersistenceTest {
    private lateinit var context: Context
    private lateinit var graph: AppGraph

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

    @Test fun versionEightReminderRowsUpgradeWithoutLosingTheirIdentityOrTrigger() {
        val databaseName = "notify-reminder-v8-test.db"
        context.deleteDatabase(databaseName)
        val legacyHelper = ScheduleDbHelper(context, databaseName)
        val legacy = context.openOrCreateDatabase(databaseName, Context.MODE_PRIVATE, null)
        legacyHelper.createSchema(legacy, ScheduleDbHelper.DATABASE_VERSION)
        legacy.execSQL("ALTER TABLE reminder RENAME TO reminder_with_recurrence")
        legacy.execSQL(
            """CREATE TABLE reminder (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                item_id INTEGER NOT NULL REFERENCES item(id) ON DELETE CASCADE,
                trigger_at TEXT NOT NULL,
                request_code INTEGER NOT NULL UNIQUE,
                status TEXT NOT NULL DEFAULT 'scheduled', label TEXT,
                explicit INTEGER NOT NULL DEFAULT 0)"""
        )
        legacy.execSQL("DROP TABLE reminder_with_recurrence")
        legacy.execSQL("CREATE INDEX reminder_item_status ON reminder(item_id, status, trigger_at)")
        legacy.execSQL(
            "INSERT INTO item(type,title,due,due_at,created_at) VALUES('task','Legacy task','2099-01-01T09:00:00.000Z',NULL,'2026-01-01T00:00:00.000Z')"
        )
        legacy.execSQL(
            "INSERT INTO reminder(item_id,trigger_at,request_code,status,label,explicit) VALUES(1,'2099-01-01T09:00:00.000Z',7001,'scheduled','keep',1)"
        )
        legacy.version = 8
        legacy.close()
        legacyHelper.close()

        val upgraded = ScheduleDbHelper(context, databaseName)
        val db = upgraded.writableDatabase
        try {
            val reminder = ReminderStore.list(db, 1).single()
            assertEquals(7001, reminder.requestCode)
            assertEquals("2099-01-01T09:00:00.000Z", reminder.triggerAt)
            assertEquals("scheduled", reminder.status)
            assertEquals("keep", reminder.label)
            assertEquals(true, reminder.explicit)
            assertNull(reminder.recurrenceRule)
            assertNull(reminder.localTime)
            assertEquals(ScheduleDbHelper.DATABASE_VERSION, db.version)
        } finally {
            upgraded.close()
            context.deleteDatabase(databaseName)
        }
    }

    @Test fun versionNineUpgradeCreatesDurableFeatureTablesAndPreservesItemsAndReminders() {
        val databaseName = "notify-durable-v9-test.db"
        context.deleteDatabase(databaseName)
        val legacyHelper = ScheduleDbHelper(context, databaseName)
        val legacy = context.openOrCreateDatabase(databaseName, Context.MODE_PRIVATE, null)
        legacyHelper.createSchema(legacy, ScheduleDbHelper.DATABASE_VERSION)
        val due = "2099-12-20T17:00:00.000Z"
        legacy.execSQL(
            "INSERT INTO item(type,title,due,due_at,created_at) VALUES('task','Preserve this task',?,?,?)",
            arrayOf(due, due, "2026-01-01T00:00:00.000Z"),
        )
        legacy.execSQL(
            "INSERT INTO reminder(item_id,trigger_at,request_code,status,label,explicit) VALUES(1,?,9101,'scheduled','Preserve',1)",
            arrayOf("2099-12-19T09:00:00.000Z"),
        )
        listOf("agent_transcript", "agent_side_effect", "agent_run", "model_usage", "notification_processing")
            .forEach { legacy.execSQL("DROP TABLE $it") }
        legacy.version = 9
        legacy.close()
        legacyHelper.close()

        val upgraded = ScheduleDbHelper(context, databaseName)
        try {
            val db = upgraded.writableDatabase
            assertEquals(ScheduleDbHelper.DATABASE_VERSION, db.version)
            assertEquals("Preserve this task", ItemRepository(upgraded).get(1)?.title)
            assertEquals("2099-12-20T17:00:00.000Z", ItemRepository(upgraded).get(1)?.dueAt)
            assertEquals(9101, ReminderStore.list(db, 1).single().requestCode)
            for (table in listOf("notification_processing", "model_usage", "agent_run", "agent_side_effect", "agent_transcript")) {
                assertEquals(table, db.rawQuery(
                    "SELECT name FROM sqlite_master WHERE type='table' AND name=?", arrayOf(table)
                ).use { cursor -> if (cursor.moveToFirst()) cursor.getString(0) else null })
            }
            assertTrue(db.rawQuery("PRAGMA table_info(notification_processing)", null).use { cursor ->
                val name = cursor.getColumnIndexOrThrow("name")
                buildSet { while (cursor.moveToNext()) add(cursor.getString(name)) }.contains("draft_id")
            })
            val runId = AgentRunStore(upgraded).start("legacy-session", 1_800_000_000_000L)
            AgentTranscriptStore(upgraded).append(
                runId, 1, AgentTranscriptStore.Kind.USER_MESSAGE, "Synthetic migration check",
                now = 1_800_000_000_000L,
            )
            assertEquals(AgentTranscriptStore.Kind.USER_MESSAGE, AgentTranscriptStore(upgraded).list(runId).single().kind)
        } finally {
            upgraded.close()
            context.deleteDatabase(databaseName)
        }
    }

    @Test fun versionElevenNotificationJournalUpgradeAddsDraftLinkWithoutDroppingRows() {
        val databaseName = "notify-notification-v11-test.db"
        context.deleteDatabase(databaseName)
        val legacyHelper = ScheduleDbHelper(context, databaseName)
        val legacy = context.openOrCreateDatabase(databaseName, Context.MODE_PRIVATE, null)
        legacyHelper.createSchema(legacy, 11)
        legacy.execSQL("DROP INDEX notification_processing_status")
        legacy.execSQL("ALTER TABLE notification_processing RENAME TO notification_processing_v12")
        legacy.execSQL("""CREATE TABLE notification_processing (
            id TEXT PRIMARY KEY, source_app TEXT, source_sender TEXT, raw_content TEXT NOT NULL,
            document_uri TEXT, status TEXT NOT NULL, attempt INTEGER NOT NULL DEFAULT 0,
            item_ids_json TEXT NOT NULL DEFAULT '[]', error_kind TEXT, created_at TEXT NOT NULL,
            updated_at TEXT NOT NULL)""")
        legacy.execSQL("""INSERT INTO notification_processing
            (id,source_app,source_sender,raw_content,status,attempt,item_ids_json,created_at,updated_at)
            VALUES('retained','synthetic.app','sender','synthetic notification','RECOVERABLE',2,'[17]',?,?)""",
            arrayOf("2026-01-01T00:00:00.000Z", "2026-01-01T00:01:00.000Z"))
        legacy.execSQL("DROP TABLE notification_processing_v12")
        legacy.execSQL("CREATE INDEX notification_processing_status ON notification_processing(status, updated_at)")
        legacy.version = 11
        legacy.close()
        legacyHelper.close()

        val upgraded = ScheduleDbHelper(context, databaseName)
        try {
            val db = upgraded.writableDatabase
            assertEquals(ScheduleDbHelper.DATABASE_VERSION, db.version)
            val columns = db.rawQuery("PRAGMA table_info(notification_processing)", null).use { cursor ->
                val name = cursor.getColumnIndexOrThrow("name")
                buildSet { while (cursor.moveToNext()) add(cursor.getString(name)) }
            }
            assertTrue(columns.contains("draft_id"))
            assertEquals("synthetic notification", db.rawQuery(
                "SELECT raw_content FROM notification_processing WHERE id='retained'", null
            ).use { cursor -> cursor.moveToFirst(); cursor.getString(0) })
        } finally {
            upgraded.close()
            context.deleteDatabase(databaseName)
        }
    }

    @Test fun recurringReminderAdvancesDurablyAndIsRecreatedAfterSchedulerRestart() {
        val zone = ZoneId.systemDefault()
        val date = LocalDate.now(zone).plusDays(1)
        val time = LocalTime.of(9, 15)
        val first = date.atTime(time).atZone(zone).toInstant().toEpochMilli()
        val rule = ReminderRecurrence.weeklyRule(date)
        val itemId = createUndatedTask(first, rule, time)
        val reminder = ReminderStore.list(graph.helper.readableDatabase, itemId).single()

        val delivery = ReminderStore.consumeDue(
            graph.helper.writableDatabase,
            reminder.id,
            first,
            first + 1,
            zone
        )

        assertEquals(ReminderStore.Delivery(itemId, recurring = true), delivery)
        val advanced = ReminderStore.list(graph.helper.readableDatabase, itemId).single()
        assertEquals(reminder.id, advanced.id)
        assertEquals("scheduled", advanced.status)
        assertEquals(
            ReminderRecurrence.nextAfter(first, rule, time.toString(), zone),
            ScheduleTime.epoch(advanced.triggerAt)
        )

        ReminderScheduler(context).reconcileAll(graph.helper.readableDatabase)
        val scheduled = ReminderStore.list(graph.helper.readableDatabase, itemId).single()
        val pending = android.app.PendingIntent.getBroadcast(
            context,
            scheduled.requestCode,
            android.content.Intent(ReminderScheduler.ACTION_REMINDER)
                .setPackage(context.packageName)
                .setClass(context, com.example.qqaihelper.reminder.ReminderReceiver::class.java)
                .setData(android.net.Uri.parse("notify://reminder/${scheduled.id}")),
            android.app.PendingIntent.FLAG_NO_CREATE or android.app.PendingIntent.FLAG_IMMUTABLE
        )
        assertNotNull("The persisted next occurrence should be rescheduled after restart", pending)
        pending.cancel()
    }

    @Test fun backupRestorePreservesExplicitRecurrenceRuleAndLocalTime() {
        val zone = ZoneId.systemDefault()
        val date = LocalDate.now(zone).plusDays(1)
        val time = LocalTime.of(9, 15)
        val first = date.atTime(time).atZone(zone).toInstant().toEpochMilli()
        val rule = ReminderRecurrence.monthlyRule(date)
        val itemId = createUndatedTask(first, rule, time)
        val archive = ByteArrayOutputStream().also {
            SqliteBackup(context, graph.helper).export(it)
        }.toByteArray()

        ReminderStore.cancelForItem(graph.helper.writableDatabase, itemId)
        SqliteBackup(context, graph.helper).restore(ByteArrayInputStream(archive))

        val restored = ReminderStore.list(graph.helper.readableDatabase, itemId).single()
        assertEquals(true, restored.explicit)
        assertEquals(rule, restored.recurrenceRule)
        assertEquals(time.toString(), restored.localTime)
        assertEquals(ScheduleTime.iso(first), restored.triggerAt)
    }

    private fun createUndatedTask(firstReminder: Long, rule: String, time: LocalTime): Long {
        val now = System.currentTimeMillis()
        val timestamp = ScheduleTime.iso(now)
        return graph.items.create(
            Item(
                id = 0, eventId = null, type = ItemType.TASK, title = "Remember this",
                due = timestamp, dueInferred = false, dueRaw = null, nextOccurrence = null,
                rrule = null, done = false, content = null, sourceItems = null,
                mergedInto = null, deletedAt = null, sourceApp = null, sourceSender = null,
                importance = null, aiCreated = false, createdAt = timestamp, updatedAt = null,
                dueAt = null
            ),
            now,
            listOf(
                ReminderStore.Spec(
                    triggerAt = ScheduleTime.iso(firstReminder),
                    recurrenceRule = rule,
                    localTime = time.toString()
                )
            )
        )
    }
}
