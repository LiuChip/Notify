package com.example.qqaihelper.data

import android.content.Context
import android.content.SharedPreferences
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteException
import com.example.qqaihelper.reminder.ReminderRecoveryStore
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import org.json.JSONException
import java.nio.file.Files

/** Application-wide export and transactional restore coordinator for the version-two archive. */
class ApplicationBackup(
    context: Context,
    private val helper: ScheduleDbHelper,
    private val afterRestore: () -> Unit = {}
) {
    private val app = context.applicationContext
    private val prefs: SharedPreferences by lazy { app.getSharedPreferences("app_settings", Context.MODE_PRIVATE) }
    private val archive = BackupArchive(app)
    private val schedule by lazy { SqliteBackup(app, helper) }
    internal var restoreJournal = BackupRestoreJournal(app, helper)
        private set

    internal fun setRestoreJournalForTest(journal: BackupRestoreJournal) {
        restoreJournal = journal
    }

    private val journal get() = restoreJournal

    /** Cold-start hook. A normal launch only checks the private journal file's existence. */
    fun recoverInterruptedRestore() = synchronized(LOCK) {
        StorageUsage.withBudgetLock { journal.recover() }
    }

    fun estimateFiles(parts: Set<BackupPart>): Map<BackupPart, Long> {
        val chatHelper = ConversationDatabase(app)
        try {
            val chat = chatHelper.readableDatabase
            val db = helper.readableDatabase
            return if (BackupPart.ATTACHMENTS in parts || BackupPart.WORKSPACES in parts || BackupPart.TOOLS in parts) {
                archive.candidates(parts, db, chat).groupBy { it.first.part }.mapValues { it.value.sumOf { pair -> pair.first.size } }
            } else emptyMap()
        } finally {
            chatHelper.close()
        }
    }

    fun export(output: OutputStream, parts: Set<BackupPart>, password: CharArray? = null) {
        require(parts.isNotEmpty())
        require(BackupPart.CHATS in parts || parts.none { it == BackupPart.ATTACHMENTS || it == BackupPart.WORKSPACES }) {
            "会话附件和工作区必须与对应的 Agent 会话一起备份。"
        }
        synchronized(LOCK) {
            recoverInterruptedRestore()
            val temp = File.createTempFile("notify-export-", ".db", app.cacheDir)
            val chatHelper = ConversationDatabase(app)
            try {
                val source = helper.writableDatabase
                val chat = chatHelper.writableDatabase
                val files = source.transaction {
                    chat.transaction {
                        SQLiteDatabase.openOrCreateDatabase(temp, null).use { snapshot ->
                            helper.createSchema(snapshot, ScheduleDbHelper.DATABASE_VERSION)
                            snapshot.version = ScheduleDbHelper.DATABASE_VERSION
                            if (BackupPart.CHATS in parts) chatHelper.onCreate(snapshot)
                            snapshot.transaction {
                                BackupPlan.selectedTables(parts).forEach { table ->
                                    val origin = if (table.startsWith("chat_")) chat else source
                                    copyTable(origin, snapshot, table, parts)
                                }
                                copySequences(source, snapshot, BackupPlan.selectedTables(parts))
                            }
                        }
                        archive.candidates(parts, source, chat)
                    }
                }
                val preferences = if (BackupPart.ITEMS in parts) schedule.exportPreferences() else "{}"
                archive.write(output, temp, preferences, parts, false, password, files)
            } finally {
                chatHelper.close()
                SQLiteDatabase.deleteDatabase(temp)
            }
        }
    }

    fun preview(input: InputStream, mode: RestoreMode, password: CharArray? = null,
        selected: Set<BackupPart>? = null): BackupPreview =
        process(input, mode, password, selected, false).first

    fun restore(input: InputStream, mode: RestoreMode, password: CharArray? = null,
        expected: BackupPreview? = null): SqliteBackup.RestoreResult {
        val parts = expected?.changes?.map { it.part }?.toSet()
        val result = requireNotNull(process(input, mode, password, parts, true, expected).second)
        try { afterRestore() } catch (_: Exception) { }
        return result
    }

    private fun process(input: InputStream, mode: RestoreMode, password: CharArray?,
        selected: Set<BackupPart>?, apply: Boolean, expected: BackupPreview? = null): Pair<BackupPreview, SqliteBackup.RestoreResult?> =
        synchronized(LOCK) {
            StorageUsage.withBudgetLock {
                journal.recover()
                val initialUsage = StorageUsage.measure(app)
                val staging = Files.createTempDirectory(app.cacheDir.toPath(), "notify-import-").toFile()
                var outcome: Pair<BackupPreview, SqliteBackup.RestoreResult?>? = null
                try {
                    val contents = archive.read(input, staging, password, apply)
                    val parts = selected ?: contents.parts
                    require(parts.isNotEmpty() && contents.parts.containsAll(parts))
                    require(BackupPart.CHATS in parts || parts.none {
                        it == BackupPart.ATTACHMENTS || it == BackupPart.WORKSPACES
                    }) { "会话附件和工作区必须与对应的 Agent 会话一起恢复。" }
                    val database = File(staging, BackupArchive.DB)
                    val prefsToApply = if (BackupPart.ITEMS in parts) {
                        schedule.parsePreferences(contents.prefs).filterKeys { mode == RestoreMode.REPLACE || !prefs.contains(it) }
                    } else emptyMap()
                    val withChats = BackupPart.CHATS in contents.parts
                    schedule.openAndValidateDatabase(database, contents.databaseVersion, withChats).use { incoming ->
                        if (withChats) {
                            incoming.rawQuery("SELECT id FROM chat_session", null).use { rows ->
                                while (rows.moveToNext()) {
                                    val id = rows.getString(0)
                                    require(java.util.UUID.fromString(id).toString() == id)
                                }
                            }
                            if (BackupPart.ATTACHMENTS in contents.parts) {
                                val references = BackupArchive.attachmentRefs(incoming)
                                val archived = contents.files.keys.filter { it.part == BackupPart.ATTACHMENTS }
                                    .associate { it.key to (it.size to it.hash) }
                                require(references == archived) { "Attachment manifest does not match chat references" }
                            }
                        }
                    }
                    if (apply) {
                        val incomingBytes = contents.files.keys.filter { it.part in parts && it.part != BackupPart.TOOLS }
                            .filterNot { it.destination(app).exists() }.sumOf { it.size }
                        if (initialUsage.appBytes + incomingBytes > StorageUsage.HARD_LIMIT_BYTES) {
                            throw IOException("应用数据超出 300 MB 存储上限。")
                        }
                        if (app.cacheDir.usableSpace < database.length() + incomingBytes + 1024L * 1024) {
                            throw IOException("设备可用空间不足，未应用备份。")
                        }
                    }
                    withDatabases(database, BackupPart.CHATS in parts) { live ->
                        live.transaction {
                            val plan = BackupPlan(app, live, contents, mode, parts)
                            val preview = plan.preview()
                            require(expected == null || expected == preview) { "预览后备份或本地数据已变化，请重新预览。" }
                            if (!apply) {
                                outcome = preview to null
                                return@transaction
                            }
                            live.execSQL("PRAGMA defer_foreign_keys=ON")
                            val items = BackupPart.ITEMS in parts
                            val previous = if (items) schedule.readReminderIds(live) else emptySet()
                            journal.prepare(live, staging, plan.pendingFiles, prefsToApply)
                            plan.apply()
                            checkForeignKeys(live, "main")
                            if (BackupPart.CHATS in parts) checkForeignKeys(live, "conversations")
                            val restored = if (items) {
                                if (contents.databaseVersion < 6) EventArchiveRefresher.reviveOverdueTasks(live, System.currentTimeMillis())
                                schedule.rebuildReminders(live).also { ReminderRecoveryStore.recordRestore(live, previous + it) }
                            } else emptySet()
                            mergeSequences(live, BackupPlan.selectedTables(parts).filterNot {
                                contents.version == 1 && it == "tool"
                            })
                            if (StorageUsage.measure(app).appBytes - staging.walkTopDown().filter { it.isFile }.sumOf { it.length() } >
                                StorageUsage.HARD_LIMIT_BYTES) throw IOException("应用数据超出 300 MB 存储上限。")
                            if (prefsToApply.isNotEmpty()) schedule.applyPreferences(prefsToApply)
                            outcome = preview to SqliteBackup.RestoreResult(previous, restored, prefsToApply.keys)
                        }
                    }
                    // Cleanup after a durable commit is retryable on the next cold start.
                    if (apply) runCatching { journal.recover() }
                    requireNotNull(outcome)
                } catch (failure: Throwable) {
                    if (apply) runCatching { journal.recover() }.onFailure(failure::addSuppressed)
                    when (failure) {
                        is SQLiteException, is JSONException, is SecurityException, is java.security.GeneralSecurityException ->
                            throw IOException("备份无效、空间不足或当前文件无法读取。", failure)
                        else -> throw failure
                    }
                } finally {
                    // Recovery owns this directory while its durable journal is present. If an
                    // IO failure prevented compensation above, retaining staging lets the next
                    // cold start tell an unattempted move from a completed one.
                    if (!apply || !journal.hasPendingRestore()) staging.deleteRecursively()
                }
            }
        }

    private fun withDatabases(source: File, chats: Boolean, block: (SQLiteDatabase) -> Unit) {
        val main = helper.writableDatabase
        val restoreWal = chats && main.isWriteAheadLoggingEnabled
        if (restoreWal) main.disableWriteAheadLogging()
        val conversationHelper = if (chats) ConversationDatabase(app) else null
        try {
            val conversation = conversationHelper?.writableDatabase
            if (conversation?.isWriteAheadLoggingEnabled == true) conversation.disableWriteAheadLogging()
            SQLiteDatabase.openDatabase(main.path, null, SQLiteDatabase.OPEN_READWRITE).use { db ->
                db.setForeignKeyConstraintsEnabled(true)
                db.execSQL("ATTACH DATABASE ? AS incoming", arrayOf(source.path))
                if (conversation != null) {
                    db.execSQL("ATTACH DATABASE ? AS conversations", arrayOf(conversation.path))
                    for (schema in listOf("main", "conversations")) {
                        // A multi-file commit requires rollback journals. Devices may default a freshly
                        // opened connection to WAL or MEMORY even after disabling the WAL pool.
                        val journal = db.rawQuery("PRAGMA $schema.journal_mode=DELETE", null).use { c ->
                            check(c.moveToFirst())
                            c.getString(0).lowercase()
                        }
                        require(journal == "delete") { "无法为 $schema 启用原子恢复，当前日志模式为 $journal。" }
                        db.execSQL("PRAGMA $schema.synchronous=FULL")
                    }
                }
                block(db)
            }
        } finally {
            conversationHelper?.close()
            if (restoreWal) runCatching { main.enableWriteAheadLogging() }
        }
    }

    private fun copyTable(source: SQLiteDatabase, target: SQLiteDatabase, table: String, parts: Set<BackupPart>) {
        if (table == "chat_pending" && BackupPart.ATTACHMENTS !in parts) return
        val filter = if (table == "tool") " WHERE builtin=0" else ""
        source.rawQuery("SELECT * FROM $table$filter", null).use { cursor ->
            while (cursor.moveToNext()) {
                val values = CursorValues.read(cursor)
                if (table == "tool") {
                    values.put("builtin", 0); values.put("status", "pending")
                    values.putNull("approved_at"); values.putNull("approved_by")
                    values.putNull("sample_path"); values.putNull("expected_sha256")
                    values.putNull("predecessor_id")
                    values.put("script_path", "")
                }
                if (table == "chat_message" && BackupPart.ATTACHMENTS !in parts) {
                    values.put("attachments_json", "[]")
                    values.putNull("attachment_name")
                    values.putNull("attachment_content")
                }
                target.insertOrThrow(table, null, values)
            }
        }
    }

    private object CursorValues {
        fun read(cursor: Cursor): android.content.ContentValues =
            android.content.ContentValues(cursor.columnCount).apply {
                cursor.columnNames.forEachIndexed { index, name ->
                    when (cursor.getType(index)) {
                        Cursor.FIELD_TYPE_NULL -> putNull(name)
                        Cursor.FIELD_TYPE_INTEGER -> put(name, cursor.getLong(index))
                        Cursor.FIELD_TYPE_FLOAT -> put(name, cursor.getDouble(index))
                        Cursor.FIELD_TYPE_BLOB -> put(name, cursor.getBlob(index))
                        else -> put(name, cursor.getString(index))
                    }
                }
            }
    }

    private fun copySequences(source: SQLiteDatabase, target: SQLiteDatabase, tables: List<String>) {
        source.rawQuery("SELECT name,MAX(seq) FROM sqlite_sequence GROUP BY name", null).use { c ->
            while (c.moveToNext()) {
                val table = c.getString(0)
                if (table !in tables || table !in AUTOINCREMENT) continue
                target.delete("sqlite_sequence", "name=?", arrayOf(table))
                target.execSQL("INSERT INTO sqlite_sequence(name,seq) VALUES(?,?)", arrayOf(table, c.getLong(1)))
            }
        }
    }

    private fun mergeSequences(db: SQLiteDatabase, tables: List<String>) {
        tables.filter { it in AUTOINCREMENT }.forEach { table ->
            val seq = android.database.DatabaseUtils.longForQuery(db, """
                SELECT COALESCE(MAX(value),0) FROM (
                    SELECT seq AS value FROM main.sqlite_sequence WHERE name=?
                    UNION ALL SELECT seq FROM incoming.sqlite_sequence WHERE name=?
                    UNION ALL SELECT MAX(id) FROM main.$table
                )
            """.trimIndent(), arrayOf(table, table))
            db.delete("main.sqlite_sequence", "name=?", arrayOf(table))
            db.execSQL("INSERT INTO main.sqlite_sequence(name,seq) VALUES(?,?)", arrayOf(table, seq))
        }
    }

    private fun checkForeignKeys(db: SQLiteDatabase, schema: String) {
        db.rawQuery("PRAGMA " + schema + ".foreign_key_check", null).use { if (it.moveToFirst()) throw IOException("数据库包含无效关联。") }
    }

    private fun <T> SQLiteDatabase.transaction(block: () -> T): T {
        beginTransaction()
        try { return block().also { setTransactionSuccessful() } } finally { endTransaction() }
    }

    companion object {
        private val LOCK = Any()
        private val AUTOINCREMENT = setOf("event", "item", "reminder", "item_change_history", "draft", "profile", "tool")
    }
}
