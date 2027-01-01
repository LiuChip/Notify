package com.example.qqaihelper.data

import android.content.Context
import android.database.DatabaseUtils
import android.database.sqlite.SQLiteDatabase
import java.io.ByteArrayOutputStream
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.SQLiteMode

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [35])
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class ScheduleRevisionTest {
    private val context: Context get() = RuntimeEnvironment.getApplication()
    private val name = "revision-test.db"
    private lateinit var helper: ScheduleDbHelper
    private val db get() = helper.writableDatabase
    private val revision get() = ScheduleRevision.read(db)

    @Before fun setup() {
        context.deleteDatabase(name)
        helper = ScheduleDbHelper(context, name)
    }

    @After fun cleanup() {
        helper.close()
        context.deleteDatabase(name)
    }

    @Test fun addsCounterToExistingVersionFourteenAndObservesOtherConnections() {
        context.openOrCreateDatabase(name, Context.MODE_PRIVATE, null).use { previous ->
            helper.createSchema(previous, 14)
            previous.version = 14
            previous.execSQL(INSERT_ITEM)
        }
        val initial = revision
        SQLiteDatabase.openDatabase(db.path, null, SQLiteDatabase.OPEN_READWRITE).use { other ->
            other.execSQL("UPDATE item SET title='Rescheduled' WHERE id=7")
        }
        assertTrue(revision > initial)
        val after = revision
        helper.close()
        assertEquals(after, revision)
        assertEquals("Rescheduled", DatabaseUtils.stringForQuery(db, "SELECT title FROM item WHERE id=7", null))
    }

    @Test fun committedChangesIncludeClearsMovesAndDeletesButNotReadsTouchesOrStaging() {
        fun changed(sql: String) {
            val before = revision
            db.execSQL(sql)
            assertTrue(sql, revision > before)
        }
        changed(INSERT_ITEM)
        changed("INSERT INTO event(id,title,created_at) VALUES(4,'Course','now')")
        changed("UPDATE item SET event_id=4 WHERE id=7")
        changed("UPDATE event SET title='Design' WHERE id=4")
        val before = revision
        db.execSQL("UPDATE item SET title=title, updated_at='later', content=NULL WHERE id=7")
        db.execSQL("UPDATE event SET updated_at='later' WHERE id=4")
        db.execSQL("UPDATE item SET done=1 WHERE id=100")
        db.execSQL("INSERT INTO change_transaction(id,kind,created_at) VALUES('stage','organizer','now')")
        db.execSQL("INSERT INTO model_usage(model,purpose,provider,success,created_at) VALUES('test','organizer','test',1,'now')")
        assertEquals(1L, DatabaseUtils.queryNumEntries(db, "item"))
        assertEquals(before, revision)
        changed("UPDATE item SET event_id=NULL WHERE id=7")
        changed("UPDATE item SET deleted_at='later' WHERE id=7")
        changed("DELETE FROM item WHERE id=7")
        changed("DELETE FROM event WHERE id=4")
    }

    @Test fun rollbackRevertsTheRevisionWithTheData() {
        val before = revision
        db.beginTransaction()
        try {
            db.execSQL(INSERT_ITEM)
            assertTrue(revision > before)
        } finally {
            db.endTransaction()
        }
        assertEquals(0L, DatabaseUtils.queryNumEntries(db, "item"))
        assertEquals(before, revision)
    }

    @Test fun reminderEditsCountButBookkeepingDoesNot() {
        db.execSQL(INSERT_ITEM)
        val initial = revision
        db.execSQL("INSERT INTO reminder(item_id,trigger_at,request_code) VALUES(7,'later',1)")
        assertEquals(initial, revision)
        db.execSQL("INSERT INTO reminder(item_id,trigger_at,request_code,explicit) VALUES(7,'later',2,1)")
        val created = revision
        assertTrue(created > initial)
        db.execSQL("UPDATE reminder SET label='Materials' WHERE explicit=1")
        val edited = revision
        assertTrue(edited > created)
        db.execSQL("UPDATE reminder SET request_code=9,status='delivered' WHERE explicit=1")
        assertEquals(edited, revision)
        db.execSQL("UPDATE reminder SET status='canceled' WHERE explicit=1")
        assertTrue(revision > edited)
    }

    @Test fun backupExcludesLiveTriggersAndRestorationNeverRewindsTheRevision() {
        db.execSQL(INSERT_ITEM)
        val before = revision
        val backup = SqliteBackup(context, helper)
        val bytes = ByteArrayOutputStream().also { backup.export(it) }.toByteArray()
        assertEquals(before, revision)
        db.execSQL("DELETE FROM item")
        val afterDeletion = revision
        // Restore rejects any archive carrying triggers or extra local tables.
        backup.restore(bytes.inputStream())
        assertTrue(revision > afterDeletion)
        assertEquals(1L, DatabaseUtils.queryNumEntries(db, "item"))
    }

    private companion object {
        const val INSERT_ITEM = """INSERT INTO item(id,type,title,due,created_at)
            VALUES(7,'task','Review','2099-05-04T12:00:00.000Z','2027-01-01T00:00:00.000Z')"""
    }
}
