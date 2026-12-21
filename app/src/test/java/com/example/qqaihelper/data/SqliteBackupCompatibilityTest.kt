package com.example.qqaihelper.data

import android.database.DatabaseUtils
import android.database.sqlite.SQLiteDatabase
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.SQLiteMode

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [35])
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class SqliteBackupCompatibilityTest {
    @Test
    fun restoresVersionFourScheduleAndToolLineageWithApprovalCleared() {
        val context = RuntimeEnvironment.getApplication()
        val targetName = "backup-v4-restore.db"
        val sourceFile = File.createTempFile("backup-v4-", ".db", context.cacheDir)
        val helper = ScheduleDbHelper(context, targetName)
        try {
            SQLiteDatabase.openOrCreateDatabase(sourceFile, null).use { source ->
                helper.createSchema(source, 4)
                source.version = 4
                source.execSQL(
                    "INSERT INTO event(id,title,created_at) VALUES(42,'Course','2027-01-01T00:00:00Z')"
                )
                source.execSQL(
                    """INSERT INTO tool(id,name,description,script_path,status,builtin)
                       VALUES(1,'parser','original','original.py','stale',1)"""
                )
                source.execSQL(
                    """INSERT INTO tool(id,name,description,script_path,status,predecessor_id,approved_at,approved_by)
                       VALUES(2,'parser','replacement','replacement.py','normal',1,'2027-01-01T00:00:00Z','reviewer')"""
                )
            }
            val entries = mapOf(
                "manifest.json" to """
                    {"format":"messageaihelper-sqlite-backup","formatVersion":1,"databaseVersion":4}
                """.trimIndent().toByteArray(),
                "prefs.json" to "{}".toByteArray(),
                "schedule.db" to sourceFile.readBytes()
            )
            val archive = ByteArrayOutputStream().also { output ->
                ZipOutputStream(output).use { zip ->
                    entries.forEach { (name, bytes) ->
                        zip.putNextEntry(ZipEntry(name))
                        zip.write(bytes)
                        zip.closeEntry()
                    }
                }
            }.toByteArray()

            SqliteBackup(context, helper).restore(archive.inputStream())

            val restored = helper.readableDatabase
            assertEquals("Course", DatabaseUtils.stringForQuery(restored, "SELECT title FROM event WHERE id=42", null))
            assertEquals(1L, DatabaseUtils.longForQuery(restored, "SELECT predecessor_id FROM tool WHERE id=2", null))
            assertEquals(
                2L,
                DatabaseUtils.longForQuery(
                    restored,
                    """SELECT COUNT(*) FROM tool WHERE status='pending' AND builtin=0
                       AND approved_at IS NULL AND approved_by IS NULL""",
                    null
                )
            )
        } finally {
            helper.close()
            context.deleteDatabase(targetName)
            SQLiteDatabase.deleteDatabase(sourceFile)
        }
    }
}
