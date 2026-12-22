package com.example.qqaihelper.data

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class OverdueTaskMigrationTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val name = "overdue-upgrade.db"
    private val helper = ScheduleDbHelper(context, name)

    @After fun cleanup() {
        helper.close()
        context.deleteDatabase(name)
    }

    @Test fun openingVersionFiveRecoversOnlyAutomaticallyArchivedTasks() {
        context.openOrCreateDatabase(name, Context.MODE_PRIVATE, null).use(::createLegacyRows)
        assertRecovered()
        helper.close()
        assertRecovered()
    }

    @Test fun restoringVersionFiveUsesTheSameRepairWithoutCreatingPastReminders() {
        val file = java.io.File.createTempFile("old-backup", ".db", context.cacheDir)
        try {
            SQLiteDatabase.openOrCreateDatabase(file, null).use(::createLegacyRows)
            val archive = ByteArrayOutputStream()
            ZipOutputStream(archive).use { zip ->
                zip.putNextEntry(ZipEntry("manifest.json"))
                zip.write("""{"format":"messageaihelper-sqlite-backup","formatVersion":1,"databaseVersion":5}""".toByteArray())
                zip.putNextEntry(ZipEntry("prefs.json"))
                zip.write("{}".toByteArray())
                zip.putNextEntry(ZipEntry("schedule.db"))
                zip.write(file.readBytes())
            }
            val result = SqliteBackup(context, helper).restore(archive.toByteArray().inputStream())
            assertTrue(result.restoredReminderItemIds.isEmpty())
            assertRecovered()
        } finally {
            SQLiteDatabase.deleteDatabase(file)
        }
    }

    private fun createLegacyRows(db: SQLiteDatabase) {
        helper.createSchema(db, 5)
        db.version = 5
        val past = ScheduleTime.iso(1_000)
        listOf("task", "task", "schedule", "task").forEachIndexed { index, type ->
            val id = index + 1
            db.execSQL("INSERT INTO event(id,title,status,created_at) VALUES(?,'Course','archived',?)",
                arrayOf<Any>(id, past))
            db.execSQL("INSERT INTO item(id,event_id,type,title,due,created_at) VALUES(?,?,?,'Test',?,?)",
                arrayOf<Any>(id, id, type, past, past))
        }
        db.execSQL("INSERT INTO audit_log(action,reason,created_at) VALUES('event_archive','event_id=2',?)",
            arrayOf(past))
        db.execSQL("UPDATE item SET done=1 WHERE id=4")
    }

    private fun assertRecovered() {
        assertEquals(listOf(1L), ItemRepository(helper).queryEffective(2_000).map { it.id })
        assertEquals(listOf("active", "archived", "archived", "archived"),
            EventRepository(helper).listWithSummary().map { it.status })
    }
}
