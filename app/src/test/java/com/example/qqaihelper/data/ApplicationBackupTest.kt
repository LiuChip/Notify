package com.example.qqaihelper.data

import android.content.ContentValues
import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import android.database.DatabaseUtils
import android.database.sqlite.SQLiteDatabase
import com.example.qqaihelper.data.BackupArchive.Companion.sha256
import androidx.test.core.app.ApplicationProvider
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.File
import java.nio.file.Files
import java.security.MessageDigest
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ApplicationBackupTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private lateinit var helper: ScheduleDbHelper

    @Before fun setUp() {
        context.deleteDatabase(ScheduleDbHelper.DATABASE_NAME)
        context.deleteDatabase("agent_conversations.db")
        helper = ScheduleDbHelper(context)
        context.getSharedPreferences("app_settings", Context.MODE_PRIVATE).edit().clear().commit()
    }

    @After fun tearDown() {
        helper.close()
        context.deleteDatabase(ScheduleDbHelper.DATABASE_NAME)
        context.deleteDatabase("agent_conversations.db")
        FileCleanup.delete(context.filesDir.resolve("attachments"))
        FileCleanup.delete(context.noBackupFilesDir.resolve("chat-workspaces"))
        FileCleanup.delete(context.noBackupFilesDir.resolve("tools"))
        context.noBackupFilesDir.resolve("notify-restore.json").delete()
    }

    @Test fun previewThenRestoreImportsOnlySelectedCategoryAndRejectsChangedArchive() {
        val db = helper.writableDatabase
        db.insertOrThrow("event", null, ContentValues().apply {
            put("title", "portable event")
            put("created_at", "2026-12-21T00:00:00Z")
        })
        db.insertOrThrow("draft", null, ContentValues().apply {
            put("source", "text"); put("raw_content", "secret draft")
            put("proposed_json", "{}"); put("reason", "test"); put("created_at", "2026-12-21T00:00:00Z")
        })
        val archive = ByteArrayOutputStream()
        ApplicationBackup(context, helper).export(archive, setOf(BackupPart.ITEMS, BackupPart.DRAFTS))
        val bytes = archive.toByteArray()
        db.delete("event", null, null)
        db.delete("draft", null, null)
        db.insertOrThrow("event", null, ContentValues().apply {
            put("title", "keep local"); put("created_at", "2026-12-21T00:00:00Z")
        })
        val backup = ApplicationBackup(context, helper)
        val preview = backup.preview(ByteArrayInputStream(bytes), RestoreMode.MERGE, selected = setOf(BackupPart.ITEMS))
        assertTrue(preview.changes.any { it.part == BackupPart.ITEMS && it.added == 1 })
        assertFalse(preview.changes.any { it.part == BackupPart.DRAFTS })
        backup.restore(ByteArrayInputStream(bytes), RestoreMode.MERGE, expected = preview)
        assertEquals(2L, DatabaseUtils.longForQuery(db, "SELECT count(*) FROM event", null))
        assertEquals(0L, DatabaseUtils.longForQuery(db, "SELECT count(*) FROM draft", null))
    }

    @Test fun encryptedChatAndAttachmentRoundTripAuthenticatesArchive() {
        // Incompressible payload crosses multiple encrypted records and the per-file limit.
        val payload = ByteArray(AttachmentStore.MAX_BYTES.toInt()).also { java.util.Random(42).nextBytes(it) }
        val attachmentId = UUID.randomUUID().toString()
        val hash = MessageDigest.getInstance("SHA-256").digest(payload).joinToString("") { "%02x".format(it) }
        context.filesDir.resolve("attachments").apply { mkdirs() }.resolve(attachmentId).writeBytes(payload)
        val store = ConversationStore(context)
        val session = store.createSession()
        store.addMessage(session.id, ConversationStore.ROLE_USER, "see file",
            attachments = listOf(ConversationAttachmentRef(attachmentId, "note.txt", "text/plain", payload.size.toLong(), hash)))
        val password = "a test backup passphrase".toCharArray()
        val bytes = ByteArrayOutputStream()
        ApplicationBackup(context, helper).export(bytes, setOf(BackupPart.CHATS, BackupPart.ATTACHMENTS), password)
        store.clearAllAndCreateSession()
        context.filesDir.resolve("attachments").resolve(attachmentId).delete()
        val backup = ApplicationBackup(context, helper)
        val encryptedPreview = backup.preview(ByteArrayInputStream(bytes.toByteArray()), RestoreMode.REPLACE, password)
        assertTrue(encryptedPreview.encrypted)
        assertTrue(encryptedPreview.changes.any { it.part == BackupPart.ATTACHMENTS && it.added == 1 })
        try {
            backup.preview(ByteArrayInputStream(bytes.toByteArray()), RestoreMode.REPLACE, "wrong".toCharArray())
            throw AssertionError("Wrong password should fail authentication")
        } catch (_: IOException) { }
        backup.restore(ByteArrayInputStream(bytes.toByteArray()), RestoreMode.REPLACE, password, encryptedPreview)
        assertEquals(session.id, store.latestSession()?.id)
        assertEquals("see file", store.latestSession()?.title)
        assertEquals(attachmentId, store.messages(session.id).single().attachments.single().id)
        assertEquals(hash, context.filesDir.resolve("attachments").resolve(attachmentId).sha256())
        val duplicatePreview = backup.preview(ByteArrayInputStream(bytes.toByteArray()), RestoreMode.MERGE, password)
        backup.restore(ByteArrayInputStream(bytes.toByteArray()), RestoreMode.MERGE, password, duplicatePreview)
        assertEquals(1, store.sessions().count { it.id == session.id })
        assertEquals(1, store.messages(session.id).size)
        store.close()
    }

    @Test fun restoredManualTitleSurvivesTheNextUserMessage() {
        val backup = ApplicationBackup(context, helper)
        val store = ConversationStore(context)
        try {
            val id = store.createSession().id
            store.addMessage(id, ConversationStore.ROLE_USER, "first question")
            assertTrue(store.renameSession(id, "Weekend plans"))
            val bytes = ByteArrayOutputStream().also { backup.export(it, setOf(BackupPart.CHATS)) }.toByteArray()
            store.clearAllAndCreateSession()
            backup.restore(bytes.inputStream(), RestoreMode.REPLACE)
            store.addMessage(id, ConversationStore.ROLE_USER, "second question")
            assertEquals("Weekend plans", store.sessions().single().title)
        } finally {
            store.close()
        }
    }

    @Test fun chatBackupBeforeManualTitlesRestoresWithAutomaticNaming() {
        val backup = ApplicationBackup(context, helper)
        val bytes = chatBackupBeforeManualTitles()
        val preview = backup.preview(bytes.inputStream(), RestoreMode.MERGE)
        backup.restore(bytes.inputStream(), RestoreMode.MERGE, expected = preview)
        val store = ConversationStore(context)
        try {
            val session = store.sessions().single()
            assertEquals("old title", session.title)
            store.addMessage(session.id, ConversationStore.ROLE_USER, "next question")
            assertEquals("next question", store.sessions().single().title)
        } finally {
            store.close()
        }
    }

    @Test fun chatBackupWithUnexpectedSessionColumnIsNotTreatedAsLegacy() {
        val bytes = chatBackupBeforeManualTitles(unexpectedColumn = true)
        assertThrows(IOException::class.java) {
            ApplicationBackup(context, helper).preview(bytes.inputStream(), RestoreMode.REPLACE)
        }
    }

    private fun chatBackupBeforeManualTitles(unexpectedColumn: Boolean = false): ByteArray {
        val file = File.createTempFile("legacy-chats-", ".db", context.cacheDir)
        return try {
            SQLiteDatabase.openOrCreateDatabase(file, null).use { db ->
                helper.createSchema(db, ScheduleDbHelper.DATABASE_VERSION)
                db.version = ScheduleDbHelper.DATABASE_VERSION
                ConversationDatabase(context).use { it.onCreate(db) }
                db.execSQL("DROP TABLE chat_session")
                db.execSQL("""CREATE TABLE chat_session(
                    id TEXT PRIMARY KEY NOT NULL, title TEXT NOT NULL,
                    created_at INTEGER NOT NULL, updated_at INTEGER NOT NULL
                )""")
                db.execSQL("INSERT INTO chat_session VALUES(?, 'old title', 1, 1)", arrayOf(UUID.randomUUID().toString()))
                if (unexpectedColumn) db.execSQL("ALTER TABLE chat_session ADD COLUMN unexpected TEXT")
            }
            ByteArrayOutputStream().also {
                BackupArchive(context).write(it, file, "{}", setOf(BackupPart.CHATS), false, null, emptyList())
            }.toByteArray()
        } finally {
            SQLiteDatabase.deleteDatabase(file)
        }
    }

    @Test fun failedAttachmentInstallRollsBackConversationReplacement() {
        val store = ConversationStore(context)
        val sourceSession = store.createSession()
        val payload = "attachment payload".toByteArray()
        val attachmentId = UUID.randomUUID().toString()
        val hash = MessageDigest.getInstance("SHA-256").digest(payload).joinToString("") { "%02x".format(it) }
        val attachmentRoot = context.filesDir.resolve("attachments")
        attachmentRoot.apply { mkdirs() }.resolve(attachmentId).writeBytes(payload)
        store.addMessage(sourceSession.id, ConversationStore.ROLE_USER, "source conversation",
            attachments = listOf(ConversationAttachmentRef(
                attachmentId, "note.txt", "text/plain", payload.size.toLong(), hash
            )))
        val archive = ByteArrayOutputStream().also {
            ApplicationBackup(context, helper).export(it, setOf(BackupPart.CHATS, BackupPart.ATTACHMENTS))
        }.toByteArray()

        store.clearAllAndCreateSession()
        val localSession = requireNotNull(store.latestSession())
        FileCleanup.delete(attachmentRoot)
        attachmentRoot.writeText("prevent attachment directory creation")

        val backup = ApplicationBackup(context, helper)
        val preview = backup.preview(ByteArrayInputStream(archive), RestoreMode.REPLACE)
        val failure = try {
            backup.restore(ByteArrayInputStream(archive), RestoreMode.REPLACE, expected = preview)
            throw AssertionError("An invalid attachment destination must abort restore")
        } catch (expected: IOException) {
            expected
        }

        assertEquals("Unable to create backup destination", failure.message)
        assertEquals(localSession.id, store.latestSession()?.id)
        assertTrue(store.messages(localSession.id).isEmpty())
        assertFalse(attachmentRoot.resolve(attachmentId).exists())
        store.close()
    }


    @Test fun mergeKeepsConflictsAndRejectsArchiveChangedAfterPreview() {
        val db = helper.writableDatabase
        val id = db.insertOrThrow("event", null, ContentValues().apply {
            put("title", "portable"); put("created_at", "2026-12-21T00:00:00Z")
        })
        val backup = ApplicationBackup(context, helper)
        val first = ByteArrayOutputStream().also { backup.export(it, setOf(BackupPart.ITEMS)) }.toByteArray()
        db.execSQL("UPDATE event SET title='local' WHERE id=?", arrayOf(id))
        val preview = backup.preview(ByteArrayInputStream(first), RestoreMode.MERGE)
        assertTrue(preview.changes.any { it.part == BackupPart.ITEMS && it.skipped == 1 && it.conflicts == 1 })
        backup.restore(ByteArrayInputStream(first), RestoreMode.MERGE, expected = preview)
        assertEquals("local", DatabaseUtils.stringForQuery(db, "SELECT title FROM event WHERE id=$id", null))
        db.insertOrThrow("event", null, ContentValues().apply {
            put("title", "changed archive"); put("created_at", "2026-12-21T00:00:00Z")
        })
        val changed = ByteArrayOutputStream().also { backup.export(it, setOf(BackupPart.ITEMS)) }.toByteArray()
        try {
            backup.restore(ByteArrayInputStream(changed), RestoreMode.MERGE, expected = preview)
            throw AssertionError("A changed archive must require a new preview")
        } catch (_: IllegalArgumentException) { }
        assertEquals(2L, DatabaseUtils.longForQuery(db, "SELECT count(*) FROM event", null))
    }

    @Test fun excludingAttachmentsAlsoExcludesLegacyAndPendingAttachmentContent() {
        val store = ConversationStore(context)
        val session = store.createSession()
        val payload = "private payload".toByteArray()
        val id = UUID.randomUUID().toString()
        val hash = MessageDigest.getInstance("SHA-256").digest(payload).joinToString("") { "%02x".format(it) }
        val ref = ConversationAttachmentRef(id, "secret.txt", "text/plain", payload.size.toLong(), hash)
        store.savePending(session.id, listOf(ref))
        store.addMessage(session.id, ConversationStore.ROLE_USER, "text",
            attachmentName = "secret.txt", attachmentContent = "private payload", attachments = listOf(ref))
        val bytes = ByteArrayOutputStream()
        ApplicationBackup(context, helper).export(bytes, setOf(BackupPart.CHATS))
        store.clearAllAndCreateSession()
        val backup = ApplicationBackup(context, helper)
        val preview = backup.preview(ByteArrayInputStream(bytes.toByteArray()), RestoreMode.REPLACE)
        backup.restore(ByteArrayInputStream(bytes.toByteArray()), RestoreMode.REPLACE, expected = preview)
        val restored = store.messages(session.id).single()
        assertTrue(restored.attachments.isEmpty())
        assertNull(restored.attachmentName)
        assertNull(restored.attachmentContent)
        assertTrue(store.pending(session.id).isEmpty())
        store.close()
    }

    @Test fun failedPreferenceCommitRollsBackDatabaseRowsAndPreservesLocalSettings() {
        val db = helper.writableDatabase
        val prefs = context.getSharedPreferences("app_settings", Context.MODE_PRIVATE)
        prefs.edit().putString("schedule_start", "09:30").commit()
        db.insertOrThrow("event", null, ContentValues().apply {
            put("title", "backup"); put("created_at", "2026-12-21T00:00:00Z")
        })
        val bytes = ByteArrayOutputStream()
        ApplicationBackup(context, helper).export(bytes, setOf(BackupPart.ITEMS))
        db.execSQL("UPDATE event SET title='local'")
        prefs.edit().putString("schedule_start", "10:30").commit()
        var attempts = 0
        val failingPrefs = object : SharedPreferences by prefs {
            override fun edit(): SharedPreferences.Editor {
                val editor = prefs.edit()
                return object : SharedPreferences.Editor by editor {
                    override fun commit(): Boolean {
                        val saved = editor.commit()
                        return ++attempts > 1 && saved
                    }
                }
            }
        }
        val failingContext = object : ContextWrapper(context) {
            override fun getApplicationContext(): Context = this
            override fun getSharedPreferences(name: String?, mode: Int): SharedPreferences =
                if (name == "app_settings") failingPrefs else super.getSharedPreferences(name, mode)
        }
        try {
            ApplicationBackup(failingContext, helper).restore(ByteArrayInputStream(bytes.toByteArray()), RestoreMode.REPLACE)
            throw AssertionError("Preference commit failure should roll back restore")
        } catch (_: IOException) { }
        assertEquals(2, attempts)
        assertEquals("local", DatabaseUtils.stringForQuery(db, "SELECT title FROM event", null))
        assertEquals("10:30", prefs.getString("schedule_start", null))
    }


    @Test fun toolExportExcludesBuiltInsAndReRequiresReviewAfterRestore() {
        val db = helper.writableDatabase
        db.insertOrThrow("tool", null, ContentValues().apply {
            put("name", "built-in"); put("extensions_json", "[]"); put("description", "builtin")
            put("script_path", ""); put("status", "normal"); put("builtin", 1)
            put("use_count", 0); put("success_count", 0); put("failure_count", 0)
            putNull("sample_path"); putNull("expected_sha256"); putNull("predecessor_id")
            putNull("approved_at"); putNull("approved_by"); put("recovery_reason", "")
        })
        val id = db.insertOrThrow("tool", null, ContentValues().apply {
            put("name", "user-tool"); put("extensions_json", "[]"); put("description", "user-owned")
            put("script_path", "pending.py"); put("status", "normal"); put("builtin", 0)
            put("use_count", 0); put("success_count", 0); put("failure_count", 0)
            putNull("sample_path"); putNull("expected_sha256"); putNull("predecessor_id")
            put("approved_at", "2026-12-21"); put("approved_by", "local-review"); put("recovery_reason", "")
        })
        val script = File(context.noBackupFilesDir, "tools/$id.py").apply {
            parentFile?.mkdirs()
            writeText("def run(): return 'ok'\\n")
        }
        db.execSQL("UPDATE tool SET script_path=? WHERE id=?", arrayOf(script.absolutePath, id))
        val bytes = ByteArrayOutputStream()
        ApplicationBackup(context, helper).export(bytes, setOf(BackupPart.TOOLS))
        db.delete("tool", null, null)
        script.delete()
        val backup = ApplicationBackup(context, helper)
        val preview = backup.preview(ByteArrayInputStream(bytes.toByteArray()), RestoreMode.REPLACE)
        backup.restore(ByteArrayInputStream(bytes.toByteArray()), RestoreMode.REPLACE, expected = preview)
        assertEquals(1L, DatabaseUtils.longForQuery(db, "SELECT count(*) FROM tool", null))
        assertEquals(0L, DatabaseUtils.longForQuery(db, "SELECT count(*) FROM tool WHERE builtin=1", null))
        assertEquals("pending", DatabaseUtils.stringForQuery(db, "SELECT status FROM tool WHERE id=$id", null))
        assertNull(DatabaseUtils.stringForQuery(db, "SELECT approved_at FROM tool WHERE id=$id", null))
        assertTrue(File(context.noBackupFilesDir, "tools/$id.py").isFile)
    }


    @Test fun importsDatabaseOnlyFormatOneArchive() {
        val db = helper.writableDatabase
        db.insertOrThrow("event", null, ContentValues().apply {
            put("title", "legacy event"); put("created_at", "2026-12-21T00:00:00Z")
        })
        val current = ByteArrayOutputStream().also {
            ApplicationBackup(context, helper).export(it, setOf(BackupPart.ITEMS))
        }.toByteArray()
        val entries = linkedMapOf<String, ByteArray>()
        ZipInputStream(ByteArrayInputStream(current)).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                entries[entry.name] = zip.readBytes()
                zip.closeEntry()
            }
        }
        val old = ByteArrayOutputStream()
        ZipOutputStream(old).use { zip ->
            val manifest = JSONObject()
                .put("format", "messageaihelper-sqlite-backup")
                .put("formatVersion", 1)
                .put("databaseVersion", ScheduleDbHelper.DATABASE_VERSION)
                .toString().toByteArray()
            listOf("manifest.json" to manifest, "prefs.json" to entries.getValue("prefs.json"),
                "schedule.db" to entries.getValue("schedule.db")).forEach { (name, bytes) ->
                zip.putNextEntry(ZipEntry(name)); zip.write(bytes); zip.closeEntry()
            }
        }
        db.delete("event", null, null)
        val backup = ApplicationBackup(context, helper)
        val preview = backup.preview(ByteArrayInputStream(old.toByteArray()), RestoreMode.MERGE)
        assertEquals(1, preview.formatVersion)
        assertTrue(preview.changes.any { it.part == BackupPart.ITEMS && it.added == 1 })
        backup.restore(ByteArrayInputStream(old.toByteArray()), RestoreMode.MERGE, expected = preview)
        assertEquals("legacy event", DatabaseUtils.stringForQuery(db, "SELECT title FROM event", null))
    }

    @Test fun invalidArchiveLeavesExistingRowsUntouched() {
        val db = helper.writableDatabase
        db.insertOrThrow("event", null, ContentValues().apply {
            put("title", "must survive"); put("created_at", "2026-12-21T00:00:00Z")
        })
        try {
            ApplicationBackup(context, helper).restore(ByteArrayInputStream(byteArrayOf(1, 2, 3)),
                RestoreMode.REPLACE)
            throw AssertionError("Corrupt archive should be rejected")
        } catch (_: Exception) { }
        assertEquals("must survive", DatabaseUtils.stringForQuery(db, "SELECT title FROM event", null))
    }

    @Test fun interruptedRestoreRollsBackOnlyItsOwnFilesAndSettingsAfterReopen() = recoverAfterReopen(false)

    @Test fun interruptedCleanupKeepsCommittedFilesAndSettingsAfterReopen() = recoverAfterReopen(true)

    @Test fun failedPostCommitCleanupRetainsStagingForColdStartRetry() {
        val prefs = context.getSharedPreferences("app_settings", Context.MODE_PRIVATE)
        prefs.edit().putString("schedule_start", "07:00").commit()
        helper.writableDatabase.execSQL("INSERT INTO event(title,created_at) VALUES('backup','2026-12-21')")
        val bytes = ByteArrayOutputStream().also {
            ApplicationBackup(context, helper).export(it, setOf(BackupPart.ITEMS))
        }.toByteArray()
        prefs.edit().putString("schedule_start", "06:00").commit()
        helper.writableDatabase.delete("event", null, null)

        var recoverCalls = 0
        val journal = BackupRestoreJournal(context, helper) {
            recoverCalls += 1
            if (recoverCalls == 2) throw IOException("simulated transient recovery failure")
        }
        val backup = ApplicationBackup(context, helper)
        backup.setRestoreJournalForTest(journal)
        backup.restore(bytes.inputStream(), RestoreMode.REPLACE)

        val record = context.noBackupFilesDir.resolve("notify-restore.json")
        assertTrue(record.exists())
        val staging = context.cacheDir.resolve(JSONObject(record.readText()).getString("staging"))
        assertTrue(staging.exists())
        assertEquals("backup", DatabaseUtils.stringForQuery(helper.readableDatabase, "SELECT title FROM event", null))
        assertEquals("07:00", prefs.getString("schedule_start", null))

        ApplicationBackup(context, helper).recoverInterruptedRestore()
        assertFalse(record.exists())
        assertFalse(staging.exists())
    }

    private fun recoverAfterReopen(committed: Boolean) {
        val prefs = context.getSharedPreferences("app_settings", Context.MODE_PRIVATE)
        prefs.edit().putString("schedule_start", "07:30").putString("api_key", "device-only-key").commit()
        val staging = Files.createTempDirectory(context.cacheDir.toPath(), "notify-import-").toFile()
        val files = (0..1).associate { index ->
            val file = staging.resolve("file-$index").apply { writeText("restored $index") }
            BackupFile(BackupPart.ATTACHMENTS, UUID.randomUUID().toString(), file.length(), file.sha256()) to file
        }
        val targets = files.keys.map { it.destination(context) }
        val settings = mapOf("schedule_start" to "08:00", "schedule_enabled" to true)
        val db = helper.writableDatabase
        db.beginTransaction()
        try {
            BackupRestoreJournal(context, helper).prepare(db, staging, files, settings)
            assertFalse(context.noBackupFilesDir.resolve("notify-restore.json").readText().contains("device-only-key"))
            db.execSQL("INSERT INTO event(title,created_at) VALUES('restored','2026-12-21')")
            files.forEach { (ref, source) ->
                val target = ref.destination(context)
                target.parentFile!!.mkdirs()
                Files.move(source.toPath(), target.toPath())
            }
            SqliteBackup(context, helper).applyPreferences(settings)
            if (committed) db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        // Simulate restart between SQLite completion and journal cleanup.
        helper.close()
        targets.last().writeText("independent change")
        helper = ScheduleDbHelper(context)
        repeat(2) { ApplicationBackup(context, helper).recoverInterruptedRestore() }
        assertEquals(committed, targets.first().exists())
        assertEquals("independent change", targets.last().readText())
        assertEquals("device-only-key", prefs.getString("api_key", null))
        assertEquals(if (committed) "08:00" else "07:30", prefs.getString("schedule_start", null))
        assertEquals(committed, prefs.contains("schedule_enabled"))
        assertEquals(if (committed) 1L else 0L, DatabaseUtils.queryNumEntries(helper.readableDatabase, "event"))
        assertFalse(context.noBackupFilesDir.resolve("notify-restore.json").exists())
        assertFalse(staging.exists())
    }

    @Test fun noDeviceSpaceLeavesTheTargetDatabaseAndSettingsUntouched() {
        val database = helper.writableDatabase
        val prefs = context.getSharedPreferences("app_settings", Context.MODE_PRIVATE)
        database.execSQL("INSERT INTO event(title,created_at) VALUES('backup','2026-12-21')")
        prefs.edit().putString("schedule_start", "08:00").commit()
        val bytes = ByteArrayOutputStream().also {
            ApplicationBackup(context, helper).export(it, setOf(BackupPart.ITEMS))
        }.toByteArray()
        prefs.edit().putString("schedule_start", "09:00").commit()
        database.execSQL("UPDATE event SET title='local'")
        val cache = object : File(context.cacheDir.absolutePath) {
            override fun getUsableSpace(): Long = 0L
        }
        val noSpace = object : ContextWrapper(context) {
            override fun getApplicationContext(): Context = this
            override fun getCacheDir(): File = cache
        }
        val backup = ApplicationBackup(noSpace, helper)
        val preview = backup.preview(bytes.inputStream(), RestoreMode.REPLACE)
        try {
            backup.restore(bytes.inputStream(), RestoreMode.REPLACE, expected = preview)
            throw AssertionError("No space should abort restore")
        } catch (failure: IOException) {
            assertTrue(failure.message.orEmpty().contains("可用空间不足"))
        }
        assertEquals("local", DatabaseUtils.stringForQuery(database, "SELECT title FROM event", null))
        assertEquals("09:00", prefs.getString("schedule_start", null))
    }

    @Test fun versionThreeLegacyDatabaseMigratesWithoutRestoringToolTrustOrLocalUndoCommands() {
        val file = File.createTempFile("legacy-v3-", ".db", context.cacheDir)
        val bytes = try {
            SQLiteDatabase.openOrCreateDatabase(file, null).use { old ->
                helper.createSchema(old, 3)
                old.version = 3
                old.execSQL("INSERT INTO event(title,created_at) VALUES('old package','2026-12-21')")
                old.execSQL("INSERT INTO tool(name,description,script_path,status,builtin) VALUES('legacy','old','old.py','normal',1)")
                old.execSQL("INSERT INTO change_transaction(id,status,created_at) VALUES('old-tx','proposed','2026-12-21')")
            }
            val contents = ByteArrayOutputStream()
            ZipOutputStream(contents).use { zip ->
                fun entry(name: String, payload: ByteArray) {
                    zip.putNextEntry(ZipEntry(name))
                    zip.write(payload)
                    zip.closeEntry()
                }
                entry("manifest.json", """{"format":"messageaihelper-sqlite-backup","formatVersion":1,"databaseVersion":3}""".toByteArray())
                entry("prefs.json", """{"schedule_start":"07:15"}""".toByteArray())
                entry("schedule.db", file.readBytes())
            }
            contents.toByteArray()
        } finally {
            SQLiteDatabase.deleteDatabase(file)
        }
        val backup = ApplicationBackup(context, helper)
        val preview = backup.preview(bytes.inputStream(), RestoreMode.REPLACE)
        assertEquals(3, preview.databaseVersion)
        assertEquals(1, preview.changes.single { it.part == BackupPart.TOOLS }.skipped)
        backup.restore(bytes.inputStream(), RestoreMode.REPLACE, expected = preview)
        assertEquals("old package", DatabaseUtils.stringForQuery(helper.readableDatabase, "SELECT title FROM event", null))
        assertEquals("07:15", context.getSharedPreferences("app_settings", Context.MODE_PRIVATE).getString("schedule_start", null))
        assertEquals(0, DatabaseUtils.queryNumEntries(helper.readableDatabase, "tool").toInt())
        assertEquals(0, DatabaseUtils.queryNumEntries(helper.readableDatabase, "change_transaction").toInt())
    }

    @Test fun migrationExportsOnlyPortableSettingsAndKeepsTheDestinationCredentials() {
        val settings = context.getSharedPreferences("app_settings", Context.MODE_PRIVATE)
        settings.edit().putString("schedule_start", "09:30")
            .putString("api_key", "old-secret").putString("api_key_encrypted_v1", "old-device-sealed-key")
            .putString("api_url", "old-endpoint").putBoolean("third_party_tools_enabled", true).commit()
        val backup = ApplicationBackup(context, helper)
        val bytes = ByteArrayOutputStream().also { backup.export(it, BackupPart.entries.toSet()) }.toByteArray()
        val portable = ZipInputStream(bytes.inputStream()).use { zip ->
            check(zip.nextEntry.name == "manifest.json")
            check(zip.nextEntry.name == "prefs.json")
            JSONObject(zip.readBytes().decodeToString())
        }
        assertEquals(setOf("schedule_start"), portable.keys().asSequence().toSet())
        settings.edit().clear().putString("api_key", "new-device-key").commit()
        val preview = backup.preview(bytes.inputStream(), RestoreMode.MERGE)
        backup.restore(bytes.inputStream(), RestoreMode.MERGE, expected = preview)
        assertEquals(mapOf("schedule_start" to "09:30", "api_key" to "new-device-key"), settings.all)
    }
}

private object FileCleanup {
    fun delete(file: java.io.File) { if (file.isDirectory) file.listFiles()?.forEach(::delete); file.delete() }
}

