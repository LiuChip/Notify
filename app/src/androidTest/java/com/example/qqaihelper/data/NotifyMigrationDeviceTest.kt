package com.example.qqaihelper.data

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import android.database.DatabaseUtils
import android.database.sqlite.SQLiteDatabase
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.qqaihelper.DataImporter
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Exercise both production archive adapters on synthetic stores in the automation APK only. */
@RunWith(AndroidJUnit4::class)
class NotifyMigrationDeviceTest {
    @Test fun preSqliteMemoArchiveNeverImportsPreferences() = withStores { _, target ->
        // f06559c included the entire app_settings preference file alongside memo_list.txt.
        val raw = "来源: QA\n时间: 2026-10-06 12:00:00\n摘要: 旧备忘\n内容: 第一行\n第二行"
        val archive = zip(
            "memo_list.txt" to raw.toByteArray(),
            "prefs.json" to """{"api_key":"source-only","schedule_start":"09:30"}""".toByteArray()
        )
        val migrator = LegacyMemoMigrator(target, target.helper, object : Clock {
            override fun now() = 1_798_000_000_000L
        })
        val text = DataImporter.readLegacyMemos(archive.inputStream())
        assertEquals(raw, text)
        assertEquals(1, migrator.importText(text))
        assertEquals(0, migrator.importText(DataImporter.readLegacyMemos(raw.byteInputStream())))
        assertEquals(1L, target.db.count("item WHERE title='旧备忘' AND content LIKE '%第二行%'"))
        assertEquals("target-only", target.prefs.getString("api_key", null))
        assertFalse(target.prefs.contains("schedule_start"))
    }

    @Test fun historicalScheduleV5UpgradesOnImportAndOnLocalOpen() = withStores { old, target ->
        // Use the frozen DDL: createSchema(db, 5) now also creates post-v5 tables and columns.
        val file = old.getDatabasePath(old.helper.databaseName!!)
        createHistoricalDatabase(file, "schedule-v5.sql", 5) { db ->
            db.execSQL("INSERT INTO event(id,title,status,created_at) VALUES(1,'V5','archived','2020-01-01T00:00:00Z')")
            db.execSQL("""INSERT INTO item(id,event_id,type,title,due,created_at)
                VALUES(3,1,'task','Overdue','2020-01-02T00:00:00.000Z','2020-01-01T00:00:00Z')""")
            db.execSQL("""INSERT INTO item(id,type,title,due,due_inferred,created_at)
                VALUES(4,'task','Unscheduled','2099-01-01T00:00:00.000Z',1,'2020-01-01T00:00:00Z')""")
            db.execSQL("INSERT INTO profile(fact,created_at) VALUES('V5 profile','2020-01-01T00:00:00Z')")
            db.execSQL("""INSERT INTO draft(source,raw_content,proposed_json,reason,created_at)
                VALUES('text','V5 draft','{}','QA','2020-01-01T00:00:00Z')""")
        }
        val manifest = """{"format":"messageaihelper-sqlite-backup","formatVersion":1,"databaseVersion":5}"""
        val archive = zip("manifest.json" to manifest.toByteArray(), "prefs.json" to "{}".toByteArray(),
            "schedule.db" to file.readBytes())
        val backup = ApplicationBackup(target, target.helper)
        val preview = backup.preview(archive.inputStream(), RestoreMode.MERGE)
        assertEquals(5, preview.databaseVersion)
        assertUnchanged(target)
        backup.restore(archive.inputStream(), RestoreMode.MERGE, expected = preview)
        assertEquals(1L, target.db.count("event WHERE title='Local'"))
        for (db in listOf(target.db, old.db)) {
            assertEquals(ScheduleDbHelper.DATABASE_VERSION, db.version)
            assertEquals(1L, db.count("item WHERE id=3 AND due_at=due AND parent_id IS NULL"))
            assertEquals(1L, db.count("event WHERE id=1 AND status='active'"))
            assertEquals(1L, db.count("item WHERE id=4 AND due_at IS NULL"))
            assertEquals(1L, db.count("profile WHERE fact='V5 profile' AND category='general' AND updated_at=created_at"))
            assertEquals(1L, db.count("draft WHERE raw_content='V5 draft' AND status='pending'"))
        }
    }

    @Test fun historicalChatV2PreservesInlineAttachmentsAcrossExportAndImport() = withStores { old, target ->
        val session = UUID.randomUUID().toString()
        createHistoricalDatabase(old.getDatabasePath("agent_conversations.db"), "chat-v2.sql", 2) { db ->
            db.execSQL("INSERT INTO chat_session VALUES(?, 'QA', 1, 2)", arrayOf(session))
            db.execSQL("""INSERT INTO chat_message(session_id,role,content,events_json,complete,
                created_at,attachment_name,attachment_content)
                VALUES(?,'user','V2 message','[]',1,2,'qa.txt','V2 attachment')""", arrayOf(session))
        }
        val archive = ByteArrayOutputStream().also {
            ApplicationBackup(old, old.helper).export(it, setOf(BackupPart.CHATS, BackupPart.ATTACHMENTS))
        }.toByteArray()
        val backup = ApplicationBackup(target, target.helper)
        val preview = backup.preview(archive.inputStream(), RestoreMode.MERGE)
        backup.restore(archive.inputStream(), RestoreMode.MERGE, expected = preview)
        for (context in listOf(old, target)) {
            val chat = ConversationStore(context)
            try {
                val message = chat.messages(session).single()
                assertEquals("V2 message", message.content)
                assertEquals("qa.txt", message.attachmentName)
                assertEquals("V2 attachment", message.attachmentContent)
                assertTrue(chat.pending(session).isEmpty())
            } finally {
                chat.close()
            }
        }
    }

    private fun createHistoricalDatabase(file: File, asset: String, version: Int, seed: (SQLiteDatabase) -> Unit) {
        check(!file.exists())
        val assets = InstrumentationRegistry.getInstrumentation().context.assets
        val schema = assets.open("migration/$asset").bufferedReader().use { it.readText() }
        SQLiteDatabase.openOrCreateDatabase(file, null).use { db ->
            schema.substringAfter('\n').split(';').map { it.trim() }.filter { it.isNotEmpty() }.forEach { db.execSQL(it) }
            db.version = version
            seed(db)
        }
    }

    private fun zip(vararg entries: Pair<String, ByteArray>): ByteArray = ByteArrayOutputStream().also { bytes ->
        ZipOutputStream(bytes).use { zip ->
            for ((name, data) in entries) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(data)
                zip.closeEntry()
            }
        }
    }.toByteArray()

    @Test fun legacyExportMergesIntoNotifyWithoutTransferringTrust() = withStores { old, target ->
        val bytes = exportLegacy(old)
        val backup = ApplicationBackup(target, target.helper)
        val preview = backup.preview(bytes.inputStream(), RestoreMode.MERGE)
        assertEquals(1, preview.formatVersion)
        val changes = preview.changes.associateBy { it.part }
        assertEquals(2, changes.getValue(BackupPart.ITEMS).added)
        assertEquals(1, changes.getValue(BackupPart.DRAFTS).added)
        assertEquals(1, changes.getValue(BackupPart.PROFILES).added)
        assertEquals(1, changes.getValue(BackupPart.RULES).added)
        assertEquals(1, changes.getValue(BackupPart.TOOLS).skipped)
        assertUnchanged(target)

        val result = backup.restore(bytes.inputStream(), RestoreMode.MERGE, expected = preview)
        assertEquals(setOf("schedule_start"), result.preferenceKeysApplied)
        assertEquals("09:30", target.prefs.getString("schedule_start", null))
        assertEquals("20:00", target.prefs.getString("schedule_end", null))
        assertEquals("target-only", target.prefs.getString("api_key", null))
        assertEquals(1L, target.db.count("event WHERE title='Local'"))
        assertEquals(1L, target.db.count("item i JOIN event e ON i.event_id=e.id WHERE i.title='Task' AND e.title='Legacy'"))
        assertEquals(1L, target.db.count("draft WHERE raw_content='Review' AND status='pending'"))
        assertEquals(1L, target.db.count("profile WHERE fact='Fixture'"))
        assertEquals(1L, target.db.count("capture_rule WHERE package_name='example.fixture'"))
        assertEquals(0L, target.db.count("tool"))
        assertEquals(1L, old.db.count("item WHERE title='Task'"))
        assertEquals("source-only", old.prefs.getString("api_key", null))
    }

    @Test fun damagedArchiveAndInterruptedWritePreserveTarget() = withStores { old, target ->
        val bytes = exportLegacy(old)
        val backup = ApplicationBackup(target, target.helper)
        val preview = backup.preview(bytes.inputStream(), RestoreMode.REPLACE)
        try {
            backup.restore(bytes.copyOf(bytes.size / 2).inputStream(), RestoreMode.REPLACE, expected = preview)
            fail("Truncated archive accepted")
        } catch (_: IOException) {
            assertUnchanged(target)
        }

        // Abort after the replacement has deleted local events and inserted the incoming task.
        target.db.execSQL("""
            CREATE TRIGGER abort_draft BEFORE INSERT ON draft
            WHEN EXISTS (SELECT 1 FROM item WHERE title='Task')
            BEGIN SELECT RAISE(ABORT, 'fixture write failure'); END
        """.trimIndent())
        try {
            backup.restore(bytes.inputStream(), RestoreMode.REPLACE, expected = preview)
            fail("Expected the draft write to abort the transaction")
        } catch (failure: IOException) {
            assertTrue(failure.cause?.message.orEmpty().contains("fixture write failure"))
        }
        backup.recoverInterruptedRestore()
        assertUnchanged(target)
        target.db.execSQL("DROP TRIGGER abort_draft")
        backup.restore(bytes.inputStream(), RestoreMode.REPLACE, expected = preview)
        assertEquals(1L, target.db.count("event WHERE title='Legacy'"))
        assertEquals("18:00", target.prefs.getString("schedule_end", null))
        assertEquals("target-only", target.prefs.getString("api_key", null))
    }

    private fun exportLegacy(old: Store): ByteArray {
        old.db.execSQL("INSERT INTO event(id,title,created_at) VALUES(1,'Legacy','2026-12-15T00:00:00Z')")
        old.db.execSQL("INSERT INTO item(event_id,type,title,due,created_at) VALUES(1,'task','Task','','2026-12-15T00:00:00Z')")
        old.db.execSQL("INSERT INTO draft(source,raw_content,proposed_json,reason,created_at) VALUES('text','Review','{}','QA','2026-12-15T00:00:00Z')")
        old.db.execSQL("INSERT INTO profile(fact,created_at) VALUES('Fixture','2026-12-15T00:00:00Z')")
        old.db.execSQL("INSERT INTO capture_rule(package_name) VALUES('example.fixture')")
        old.db.execSQL("INSERT INTO tool(name,description,script_path,status) VALUES('Fixture','QA','fixture.py','normal')")
        check(old.prefs.edit().putString("schedule_start", "09:30").putString("schedule_end", "18:00")
            .putString("api_key", "source-only").commit())
        val bytes = ByteArrayOutputStream().also { SqliteBackup(old, old.helper).export(it) }.toByteArray()
        ZipInputStream(bytes.inputStream()).use { zip ->
            check(generateSequence { zip.nextEntry }.any { it.name == "prefs.json" })
            val prefs = JSONObject(zip.readBytes().toString(Charsets.UTF_8))
            assertFalse(prefs.has("api_key"))
        }
        return bytes
    }

    private fun assertUnchanged(target: Store) {
        assertEquals(1L, target.db.count("event"))
        assertEquals(1L, target.db.count("event WHERE title='Local'"))
        assertEquals(0L, target.db.count("item"))
        assertEquals(0L, target.db.count("draft"))
        assertFalse(target.prefs.contains("schedule_start"))
        assertEquals("20:00", target.prefs.getString("schedule_end", null))
        assertEquals("target-only", target.prefs.getString("api_key", null))
    }

    private fun SQLiteDatabase.count(from: String) =
        DatabaseUtils.longForQuery(this, "SELECT COUNT(*) FROM $from", null)

    private fun withStores(test: (Store, Store) -> Unit) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        assumeTrue(context.packageName == "com.github.liuchip.notify.automation")
        Store(context).use { old ->
            Store(context).use { target ->
                target.db.execSQL("INSERT INTO event(id,title,created_at) VALUES(42,'Local','2026-12-20T00:00:00Z')")
                check(target.prefs.edit().putString("api_key", "target-only").putString("schedule_end", "20:00").commit())
                test(old, target)
            }
        }
    }

    /** Redirect app-wide preferences and restore journals as well as both database names. */
    private class Store(base: Context) : ContextWrapper(base), AutoCloseable {
        private val name = "migration-${UUID.randomUUID()}"
        private val journalDir = Files.createTempDirectory(base.cacheDir.toPath(), name).toFile()
        val helper = ScheduleDbHelper(this, "$name.db")
        val db get() = helper.writableDatabase
        val prefs = base.getSharedPreferences(name, MODE_PRIVATE)
        override fun getApplicationContext(): Context = this
        override fun getNoBackupFilesDir(): File = journalDir
        override fun getDatabasePath(name: String): File =
            super.getDatabasePath(if (name == "agent_conversations.db") chatName else name)
        private val chatName = "$name-chat.db"
        override fun getSharedPreferences(name: String, mode: Int): SharedPreferences {
            check(name == "app_settings")
            return prefs
        }
        override fun close() {
            helper.close()
            deleteDatabase("$name.db")
            deleteDatabase(chatName)
            deleteSharedPreferences(name)
            journalDir.deleteRecursively()
        }
    }
}
