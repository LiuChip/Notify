package com.example.qqaihelper

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import android.database.DatabaseUtils
import android.database.sqlite.SQLiteDatabase
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.qqaihelper.data.ApplicationBackup
import com.example.qqaihelper.data.BackupPart
import com.example.qqaihelper.data.ConversationStore
import com.example.qqaihelper.data.RestoreMode
import com.example.qqaihelper.data.ScheduleDbHelper
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.nio.file.Files
import java.util.UUID
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LegacyExportDeviceTest {
    @Test fun encryptedBridgePreservesSourceAndIncludesCommittedWalAndChatAttachment() = isolated { old, target ->
        val session = UUID.randomUUID().toString()
        val chatFile = old.getDatabasePath("agent_conversations.db")
        val scheduleFile = old.getDatabasePath("schedule.db")
        historicalDb(chatFile, "chat-v2.sql", 2).use { chat ->
            chat.execSQL("INSERT INTO chat_session VALUES(?,'QA',1,2)", arrayOf(session))
            chat.execSQL("""INSERT INTO chat_message(session_id,role,content,events_json,complete,
                created_at,attachment_name,attachment_content)
                VALUES(?,'user','Hello','[]',1,2,'qa.txt','Fixture body')""", arrayOf(session))
        }
        val password = "test-fixture".toCharArray()
        val archive = ByteArrayOutputStream()
        historicalDb(scheduleFile, "schedule-v5.sql", 5).use { db ->
            check(db.enableWriteAheadLogging())
            db.execSQL("""INSERT INTO item(type,title,due,created_at)
                VALUES('task','WAL task','2099-01-01T00:00:00.000Z','2026-12-15T00:00:00Z')""")
            val wal = File(scheduleFile.path + "-wal")
            assertTrue(wal.length() > 0)
            val original = listOf(scheduleFile, wal, chatFile).associateWith { it.readBytes() }
            val prefs = old.prefs.all.toMap()
            LegacyExport.write(old, archive, password, includeChats = true)
            original.forEach { (file, bytes) -> assertArrayEquals(bytes, file.readBytes()) }
            assertEquals(5, db.version)
            assertEquals(prefs, old.prefs.all)
            assertTrue(old.cacheDir.listFiles().orEmpty().isEmpty())
        }
        val bytes = archive.toByteArray()
        assertEquals("NOTIFY01", bytes.copyOf(8).toString(Charsets.US_ASCII))
        ScheduleDbHelper(target).use { helper ->
            val backup = ApplicationBackup(target, helper)
            try {
                backup.preview(bytes.inputStream(), RestoreMode.MERGE, "wrong-password".toCharArray())
                fail("Wrong password accepted")
            } catch (_: IOException) {
                assertFalse(target.prefs.contains("schedule_start"))
            }
            val preview = backup.preview(bytes.inputStream(), RestoreMode.MERGE, password)
            assertTrue(preview.encrypted)
            assertEquals(2, preview.formatVersion)
            assertEquals(setOf(BackupPart.ITEMS, BackupPart.DRAFTS, BackupPart.PROFILES, BackupPart.RULES,
                BackupPart.CHATS, BackupPart.ATTACHMENTS), preview.changes.map { it.part }.toSet())
            backup.restore(bytes.inputStream(), RestoreMode.MERGE, password, preview)
            assertEquals("WAL task", DatabaseUtils.stringForQuery(helper.readableDatabase, "SELECT title FROM item", null))
        }
        assertEquals("08:00", target.prefs.getString("schedule_start", null))
        assertEquals("target-only", target.prefs.getString("api_key", null))
        val chats = ConversationStore(target)
        try {
            assertEquals("Fixture body", chats.messages(session).single().attachmentContent)
        } finally {
            chats.close()
        }
    }

    @Test fun memoOnlyExportSkipsChatsAndCleansUpAfterProviderFailure() = isolated { old, target ->
        val memo = File(old.filesDir, "memo_list.txt").apply { writeText("来源: QA\n摘要: 旧备忘\n内容: 示例") }
        val original = memo.readBytes()
        val password = "test-fixture".toCharArray()
        val corruptChat = old.getDatabasePath("agent_conversations.db").apply { writeText("not a database") }
        try {
            LegacyExport.write(old, object : OutputStream() {
                override fun write(b: Int) { throw IOException("provider unavailable") }
            }, password, includeChats = false)
            fail("Expected provider failure")
        } catch (failure: IOException) {
            assertEquals("provider unavailable", failure.message)
        }
        assertTrue(old.cacheDir.listFiles().orEmpty().isEmpty())
        val bytes = ByteArrayOutputStream().also {
            LegacyExport.write(old, it, password, includeChats = false)
        }.toByteArray()
        assertArrayEquals(original, memo.readBytes())
        assertEquals("not a database", corruptChat.readText())
        assertFalse(old.getDatabasePath("schedule.db").exists())
        ScheduleDbHelper(target).use { helper ->
            val backup = ApplicationBackup(target, helper)
            val preview = backup.preview(bytes.inputStream(), RestoreMode.MERGE, password)
            assertEquals(BackupPart.ITEMS, preview.changes.single().part)
            backup.restore(bytes.inputStream(), RestoreMode.MERGE, password, preview)
            assertEquals("旧备忘", DatabaseUtils.stringForQuery(helper.readableDatabase, "SELECT title FROM item", null))
        }
    }

    @Test fun missingSourceAndEmptyPasswordCannotProduceMisleadingArchives() = isolated { old, _ ->
        val bytes = ByteArrayOutputStream()
        try {
            LegacyExport.write(old, bytes, charArrayOf(), includeChats = true)
            fail("Empty password accepted")
        } catch (_: IllegalArgumentException) {
            assertEquals(0, bytes.size())
        }
        try {
            LegacyExport.write(old, bytes, "test-fixture".toCharArray(), includeChats = true)
            fail("Missing source accepted")
        } catch (_: LegacyExport.NoSource) {
            assertEquals(0, bytes.size())
        }
        assertTrue(old.cacheDir.listFiles().orEmpty().isEmpty())
    }

    private fun historicalDb(file: File, asset: String, version: Int): SQLiteDatabase {
        val assets = InstrumentationRegistry.getInstrumentation().context.assets
        val schema = assets.open("migration/$asset").bufferedReader().use { it.readText() }
        return SQLiteDatabase.openOrCreateDatabase(file, null).also { db ->
            schema.substringAfter('\n').split(';').map { it.trim() }.filter { it.isNotEmpty() }.forEach { db.execSQL(it) }
            db.version = version
        }
    }

    private fun isolated(test: (Fixture, Fixture) -> Unit) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        assumeTrue(context.packageName == "com.github.liuchip.notify.automation")
        Fixture(context).use { old ->
            Fixture(context).use { target ->
                check(old.prefs.edit().putString("api_key", "source-only").putString("schedule_start", "08:00").commit())
                check(target.prefs.edit().putString("api_key", "target-only").commit())
                test(old, target)
            }
        }
    }

    private class Fixture(base: Context) : ContextWrapper(base), AutoCloseable {
        private val id = "qa-export-" + UUID.randomUUID()
        private val root = Files.createTempDirectory(base.cacheDir.toPath(), id).toFile()
        val prefs = base.getSharedPreferences(id, MODE_PRIVATE)
        override fun getApplicationContext(): Context = this
        override fun getCacheDir() = File(root, "cache").apply { mkdirs() }
        override fun getFilesDir() = File(root, "files").apply { mkdirs() }
        override fun getNoBackupFilesDir() = File(root, "private").apply { mkdirs() }
        override fun getDatabasePath(name: String) = File(root, name)
        override fun getSharedPreferences(name: String, mode: Int): SharedPreferences {
            check(name == "app_settings")
            return prefs
        }
        override fun close() {
            deleteSharedPreferences(id)
            root.deleteRecursively()
        }
    }
}
