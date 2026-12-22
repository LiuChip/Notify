package com.example.qqaihelper.data

import android.content.Context
import android.database.DatabaseUtils
import android.database.sqlite.SQLiteDatabase
import com.example.qqaihelper.agent.ChatWorkspace
import com.example.qqaihelper.data.BackupArchive.Companion.sha256
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.StandardCopyOption.ATOMIC_MOVE

/** Both preview and restore use these same predicates while holding the SQLite write lock. */
internal class BackupPlan(
    private val context: Context,
    private val db: SQLiteDatabase,
    private val archive: BackupArchive.Contents,
    private val mode: RestoreMode,
    private val parts: Set<BackupPart>
) {
    private val legacy = archive.version == 1
    private val replace = mode == RestoreMode.REPLACE
    private val filesToInstall = mutableMapOf<BackupFile, File>()
    val pendingFiles: Map<BackupFile, File> get() = filesToInstall
    private val blockedToolIds = mutableSetOf<String>()
    private val acceptedSessions = mutableSetOf<String>()
    private val insertions = mutableListOf<String>()
    private val deletions = mutableListOf<String>()
    private val changes = parts.associateWith { BackupChange(it, 0, 0, 0, 0, 0, 0) }.toMutableMap()
    private fun count(sql: String) = DatabaseUtils.longForQuery(db, sql, null).toInt()
    private fun report(part: BackupPart, total: Int, existing: Int, conflicts: Int, remove: Int, overwrite: Boolean) {
        val old = changes.getValue(part)
        changes[part] = old.copy(
            added = old.added + total - existing,
            skipped = old.skipped + if (overwrite) 0 else existing,
            replaced = old.replaced + if (overwrite) existing else 0,
            removed = old.removed + remove,
            conflicts = old.conflicts + conflicts
        )
    }

    fun preview(): BackupPreview {
        val tables = selectedTables(parts)
        if (!legacy && BackupPart.TOOLS in parts) {
            val keys = archive.files.keys.filter { it.part == BackupPart.TOOLS }.map { it.key }.toSet()
            val ids = db.rawQuery("SELECT id FROM incoming.tool", null).use { rows ->
                buildSet { while (rows.moveToNext()) add(rows.getString(0)) }
            }
            require(ids == keys)
        }
        if (BackupPart.CHATS in parts) {
            require(count("SELECT count(*) FROM incoming.chat_pending WHERE session_id NOT IN (SELECT id FROM incoming.chat_session)") == 0)
        }
        planFiles()
        for (table in tables) planTable(table)
        return BackupPreview(archive.version, archive.databaseVersion, archive.archiveBytes, archive.encrypted,
            changes.values.toList(), archive.hash, mode)
    }

    private fun planFiles() {
        val workspaceFiles = mutableMapOf<File, Pair<Int, Long>>()
        for ((file, staged) in archive.files) {
            if (file.part !in parts) continue
            val target = file.destination(context)
            val sessionId = if (file.part == BackupPart.WORKSPACES) file.key.substringBefore('/') else null
            if (sessionId != null && !acceptsSession(sessionId)) continue
            val existing = target.exists()
            if (existing) require(target.isFile)
            val same = existing && target.length() == file.size && target.sha256() == file.hash
            val change = changes.getValue(file.part)
            changes[file.part] = change.copy(fileBytes = change.fileBytes + file.size)
            if (file.part == BackupPart.TOOLS) {
                // Never replace executable bytes belonging to a local tool, including orphan files.
                if (count("SELECT count(*) FROM tool WHERE id=${file.key}") > 0) continue
                if (existing && !same) {
                    blockedToolIds.add(file.key)
                    continue
                }
            } else {
                if (file.part == BackupPart.ATTACHMENTS) require(!existing || same)
                report(file.part, 1, if (existing) 1 else 0, if (existing && !same) 1 else 0, 0, false)
            }
            if (existing) continue
            if (file.part == BackupPart.WORKSPACES) {
                val folder = requireNotNull(target.parentFile)
                val (count, bytes) = workspaceFiles.getOrPut(folder) {
                    val local = folder.listFiles().orEmpty()
                    local.size to local.sumOf { it.length() }
                }
                require(count < 32 && bytes + file.size <= 16L * 1024 * 1024)
                workspaceFiles[folder] = count + 1 to bytes + file.size
            }
            filesToInstall[file] = staged
        }
    }

    private fun acceptsSession(id: String): Boolean {
        if (id in acceptedSessions) return true
        val exists = db.rawQuery("SELECT 1 FROM conversations.chat_session WHERE id=?", arrayOf(id))
            .use { it.moveToFirst() }
        if (!exists) return false
        val accepted = replace || db.rawQuery("SELECT 1 FROM incoming.chat_session WHERE id=?", arrayOf(id))
            .use { it.moveToFirst() }
        if (accepted) acceptedSessions += id
        return accepted
    }

    private fun planTable(table: String) {
        val part = category(table)
        if (legacy && table == "tool") {
            val total = count("SELECT count(*) FROM incoming.tool")
            report(BackupPart.TOOLS, total, total, 0, 0, false)
            return // Legacy database-only archives contain metadata, never executable bytes.
        }
        val chat = part == BackupPart.CHATS
        val target = if (chat) "conversations.$table" else "main.$table"
        val source = "incoming.$table"
        val overwrite = replace && part != BackupPart.TOOLS
        val keys = when (table) {
            "capture_rule" -> listOf("package_name")
            "rule_stat" -> listOf("package_name", "day")
            "chat_pending" -> listOf("session_id")
            else -> listOf("id")
        }
        val schema = if (chat) "conversations" else "main"
        val columns = db.rawQuery("PRAGMA $schema.table_info($table)", null)
            .use { c -> buildList { while (c.moveToNext()) add(c.getString(1)) } }
        require(columns.isNotEmpty())
        val byId = keys.joinToString(" AND ") { "t.$it IS s.$it" }
        val differs = columns.joinToString(" OR ") { "t.$it IS NOT s.$it" }
        if (overwrite) deletions.add("DELETE FROM $target")
        if (table == "chat_pending" && BackupPart.ATTACHMENTS !in parts) {
            if (overwrite) deletions.add("DELETE FROM conversations.chat_pending WHERE session_id IN (SELECT id FROM incoming.chat_session)")
            return
        }
        val allow = when {
            chat && table != "chat_session" -> "s.session_id IN (SELECT id FROM accepted_sessions)"
            overwrite -> "1"
            else -> "NOT EXISTS (SELECT 1 FROM $target t WHERE $byId)" + dependencyFilter(table) +
                if (table == "tool" && blockedToolIds.isNotEmpty()) {
                    " AND CAST(s.id AS TEXT) NOT IN (${blockedToolIds.joinToString(",")})"
                } else ""
        }
        val frozen = if (overwrite || chat) allow else {
            // Evaluate dependencies against the original data, before inserting any parent rows.
            db.execSQL("CREATE TEMP TABLE accepted_$table AS SELECT s.rowid AS source_id FROM $source s WHERE $allow")
            db.execSQL("CREATE UNIQUE INDEX accepted_${table}_id ON accepted_$table(source_id)")
            "s.rowid IN (SELECT source_id FROM accepted_$table)"
        }
        val names = columns.filterNot { table == "chat_message" && it == "id" }
        if (table == "chat_session") {
            val sessionFilter = if (!overwrite) "NOT EXISTS (SELECT 1 FROM conversations.chat_session t WHERE t.id=s.id)" else "1"
            db.execSQL("CREATE TEMP TABLE accepted_sessions AS SELECT s.id FROM $source s WHERE $sessionFilter")
            db.rawQuery("SELECT id FROM accepted_sessions", null).use { rows ->
                while (rows.moveToNext()) acceptedSessions += rows.getString(0)
            }
            db.execSQL("CREATE UNIQUE INDEX accepted_id ON accepted_sessions(id)")
        }
        val values = names.joinToString(",") { column ->
            when {
                table == "chat_message" && BackupPart.ATTACHMENTS !in parts && column == "attachments_json" -> "'[]'"
                table == "chat_message" && BackupPart.ATTACHMENTS !in parts && column in setOf("attachment_name", "attachment_content") -> "NULL"
                table == "tool" && column == "status" -> "'pending'"
                table == "tool" && column == "builtin" -> "0"
                table == "tool" && column in listOf("approved_at", "approved_by", "sample_path", "expected_sha256") -> "NULL"
                table == "tool" && column == "script_path" ->
                    DatabaseUtils.sqlEscapeString(File(context.noBackupFilesDir, "tools").canonicalPath + "/") + " || s.id || '.py'"
                table == "tool" && column == "predecessor_id" -> "NULL"
                else -> "s.$column"
            }
        }
        val order = if (table == "chat_message") " ORDER BY s.id" else ""
        insertions.add("INSERT INTO $target(${names.joinToString(",")}) SELECT $values FROM $source s WHERE $frozen$order")
        // A conversation, including pending references and its full turn history, is one unit.
        if (chat && table != "chat_session") return
        val total = count("SELECT count(*) FROM $source")
        val matches = count("SELECT count(*) FROM $source s JOIN $target t ON $byId")
        val changed = count("SELECT count(*) FROM $source s JOIN $target t ON $byId WHERE $differs")
        val removed = if (overwrite) count("SELECT count(*) FROM $target") - matches else 0
        val blocked = if (overwrite || (chat && table == "chat_session")) 0
            else total - matches - count("SELECT count(*) FROM $source s WHERE $frozen")
        report(part, total, matches + blocked, changed + blocked, removed, overwrite)
    }

    // On merge, a new child must never bind to an unrelated local parent whose numeric ID was reused.
    private fun dependencyFilter(table: String): String = when (table) {
        "item" -> """ AND s.id NOT IN (
            WITH RECURSIVE blocked(id) AS (
                SELECT i.id FROM incoming.item i WHERE
                    i.id IN (SELECT id FROM main.item) OR i.event_id IN (SELECT id FROM main.event)
                UNION SELECT i.id FROM incoming.item i JOIN blocked b ON i.parent_id=b.id OR i.merged_into=b.id
            ) SELECT id FROM blocked)"""
        "reminder" -> " AND s.item_id IN (SELECT source_id FROM accepted_item) AND s.request_code NOT IN (SELECT request_code FROM main.reminder)"
        "item_change_history" -> " AND (s.item_id IS NULL OR s.item_id IN (SELECT source_id FROM accepted_item))"
        "rule_stat" -> " AND s.package_name NOT IN (SELECT package_name FROM main.capture_rule)"
        else -> ""
    }

    fun apply() {
        deletions.asReversed().forEach { db.execSQL(it) }
        insertions.forEach { db.execSQL(it) }
        filesToInstall.forEach { (file, staged) ->
            val target = file.destination(context)
            val parent = requireNotNull(target.parentFile)
            if (!parent.isDirectory && !parent.mkdirs()) throw IOException("Unable to create backup destination")
            try {
                Files.move(staged.toPath(), target.toPath(), ATOMIC_MOVE)
            } catch (unsupported: java.nio.file.AtomicMoveNotSupportedException) {
                Files.move(staged.toPath(), target.toPath())
            }
        }
    }

    companion object {
        // Use the same allowlist for both formats. Legacy snapshots also contain local SQL undo
        // operations, recovery jobs and runtime state that must never be replayed on a new install.
        private val portable = listOf("event", "item", "reminder", "item_change_history", "draft", "profile",
            "capture_rule", "rule_stat", "tool", "chat_session", "chat_message", "chat_pending")
        fun selectedTables(parts: Set<BackupPart>) = portable.filter { category(it) in parts }

        private fun category(table: String) = when (table) {
            "draft" -> BackupPart.DRAFTS
            "profile" -> BackupPart.PROFILES
            "capture_rule", "rule_stat" -> BackupPart.RULES
            "tool" -> BackupPart.TOOLS
            "chat_session", "chat_pending", "chat_message" -> BackupPart.CHATS
            else -> BackupPart.ITEMS
        }
    }
}
