package com.example.qqaihelper.data

import android.database.DatabaseUtils
import android.database.sqlite.SQLiteDatabase
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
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
    private fun archive(entries: Map<String, ByteArray>): ByteArray {
        val output = ByteArrayOutputStream()
        ZipOutputStream(output).use { zip ->
            for ((name, bytes) in entries) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(bytes)
                zip.closeEntry()
            }
        }
        return output.toByteArray()
    }

    @Test
    fun doesNotOpenUntestedIntermediateOrFutureVersions() {
        for (version in listOf(1, 9, 10, 11, ScheduleDbHelper.DATABASE_VERSION + 1)) {
            assertFalse(SqliteBackup.supportsDatabaseVersion(version))
        }
    }

    @Test
    fun restoresVersionFourScheduleAndToolLineageWithApprovalCleared() {
        val context = RuntimeEnvironment.getApplication()
        val targetName = "backup-v4-restore.db"
        val sourceFile = File.createTempFile("backup-v4-", ".db", context.cacheDir)
        val helper = ScheduleDbHelper(context, targetName)
        try {
            SQLiteDatabase.openOrCreateDatabase(sourceFile, null).use { source ->
                // DDL from 1c158ff. The current helper also creates tables that did not exist in v4.
                val ddl = requireNotNull(javaClass.getResource("/backup/schedule-v4.sql")).readText()
                ddl.split(';').filter { it.isNotBlank() }.forEach { source.execSQL(it.trim()) }
                source.version = 4
                source.execSQL("""INSERT INTO item(id,title,type,due,created_at)
                    VALUES(9,'Review','task','2099-05-04T12:00:00.000Z','2027-01-01T00:00:00.000Z')""")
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
            val bytes = archive(entries)

            val app = ApplicationBackup(context, helper)
            val preview = app.preview(bytes.inputStream(), RestoreMode.REPLACE)
            assertEquals(4, preview.databaseVersion)
            assertEquals(0L, DatabaseUtils.queryNumEntries(helper.readableDatabase, "item"))
            // A legacy archive has no executable files. Keep the app's normal import policy.
            assertEquals(2, preview.changes.single { it.part == BackupPart.TOOLS }.skipped)
            app.restore(bytes.inputStream(), RestoreMode.REPLACE, expected = preview)

            val restored = helper.readableDatabase
            assertEquals("2099-05-04T12:00:00.000Z",
                DatabaseUtils.stringForQuery(restored, "SELECT due_at FROM item WHERE id=9", null))
            assertEquals("Course", DatabaseUtils.stringForQuery(restored, "SELECT title FROM event WHERE id=42", null))
            assertEquals(0L, DatabaseUtils.queryNumEntries(restored, "tool"))

            // The legacy database importer preserves lineage, but never prior approvals.
            SqliteBackup(context, helper).restore(bytes.inputStream())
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
            // A known version number alone must never allow unexpected tables.
            SQLiteDatabase.openOrCreateDatabase(sourceFile, null).use {
                it.execSQL("CREATE TABLE unexpected(id INTEGER)")
            }
            val corrupt = archive(entries + ("schedule.db" to sourceFile.readBytes()))
            assertThrows(java.io.IOException::class.java) {
                SqliteBackup(context, helper).restore(corrupt.inputStream())
            }
            assertEquals("Review", DatabaseUtils.stringForQuery(restored, "SELECT title FROM item WHERE id=9", null))
        } finally {
            helper.close()
            context.deleteDatabase(targetName)
            SQLiteDatabase.deleteDatabase(sourceFile)
        }
    }
}
