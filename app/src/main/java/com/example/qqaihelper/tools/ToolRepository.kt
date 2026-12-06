package com.example.qqaihelper.tools

import android.content.ContentValues
import android.database.Cursor
import android.database.sqlite.SQLiteOpenHelper
import java.io.File
import org.json.JSONArray

/** Persistent metadata and private source storage for document tools. */
class ToolRepository(
    private val helper: SQLiteOpenHelper,
    private val toolsDirectory: File,
) {
    data class Tool(
        val id: Long,
        val name: String,
        val extensions: List<String>,
        val description: String,
        val scriptPath: String,
        val status: String,
        val lastUsed: String?,
        val useCount: Int,
        val successCount: Int,
        val failureCount: Int,
        val builtin: Boolean,
    )

    fun create(
        name: String,
        extensions: List<String>,
        description: String,
        source: String,
        builtin: Boolean,
    ): Tool {
        require(name.isNotBlank()) { "Tool name must not be blank" }
        require(source.isNotBlank()) { "Tool source must not be blank" }
        require(description.isNotBlank()) { "Tool description must not be blank" }
        val normalizedExtensions = extensions.map { it.trim().removePrefix(".").lowercase() }
            .filter(String::isNotEmpty).distinct()
        require(normalizedExtensions.isNotEmpty()) { "At least one extension is required" }
        require(normalizedExtensions.all { it.matches(EXTENSION_PATTERN) }) { "Invalid file extension" }

        val directory = ensurePrivateToolsDirectory()
        val db = helper.writableDatabase
        val values = ContentValues().apply {
            put("name", name.trim())
            put("extensions_json", JSONArray(normalizedExtensions).toString())
            put("description", description.trim().lineSequence().firstOrNull().orEmpty())
            put("script_path", "")
            put("status", if (builtin) STATUS_NORMAL else STATUS_PENDING)
            put("builtin", if (builtin) 1 else 0)
        }
        var file: File? = null
        var staging: File? = null
        var created: Tool? = null
        db.beginTransaction()
        try {
            val id = db.insertOrThrow("tool", null, values)
            file = File(directory, "$id.py")
            staging = File(directory, "$id.py.tmp")
            staging.writeText(source, Charsets.UTF_8)
            check(staging.renameTo(file)) { "Could not atomically store tool source" }
            val canonical = file.canonicalFile
            require(canonical.parentFile == directory) { "Tool source escaped private directory" }
            file.setExecutable(false, false)
            check(db.update(
                "tool",
                ContentValues().apply { put("script_path", canonical.path) },
                "id=?",
                arrayOf(id.toString()),
            ) == 1)
            created = get(id) ?: error("Inserted tool could not be loaded")
            db.setTransactionSuccessful()
        } catch (error: Throwable) {
            db.endTransaction()
            file?.delete()
            staging?.delete()
            throw error
        }
        db.endTransaction()
        return checkNotNull(created)
    }

    fun get(id: Long): Tool? = helper.readableDatabase.query(
        "tool", TOOL_COLUMNS, "id=?", arrayOf(id.toString()), null, null, null,
    ).use { cursor -> if (cursor.moveToFirst()) cursor.toTool() else null }

    fun listByLru(): List<Tool> = helper.readableDatabase.query(
        "tool", TOOL_COLUMNS, null, null, null, null,
        "CASE WHEN last_used IS NULL THEN 1 ELSE 0 END, last_used DESC, id DESC",
    ).use { cursor -> buildList { while (cursor.moveToNext()) add(cursor.toTool()) } }

    /** Return only prompt-safe descriptions for currently usable tools. */
    fun catalogDescriptions(): List<String> = helper.readableDatabase.query(
        "tool", arrayOf("extensions_json", "description"), "status=?", arrayOf(STATUS_NORMAL), null, null,
        "CASE WHEN last_used IS NULL THEN 1 ELSE 0 END, last_used DESC, id DESC",
    ).use { cursor ->
        buildList {
            while (cursor.moveToNext()) {
                val extensions = JSONArray(cursor.getString(0))
                val extText = (0 until extensions.length()).joinToString(", ") { ".${extensions.getString(it)}" }
                val description = cursor.getString(1).lineSequence().firstOrNull().orEmpty()
                add("$extText — $description")
            }
        }
    }

    fun setStatus(id: Long, status: String) {
        require(status in STATUSES) { "Unknown tool status: $status" }
        val db = helper.writableDatabase
        db.beginTransaction()
        try {
            val tool = get(id) ?: throw NoSuchElementException("Unknown tool: $id")
            val allowed = when (tool.status) {
                STATUS_PENDING -> setOf(STATUS_PENDING, STATUS_NORMAL)
                STATUS_NORMAL -> setOf(STATUS_NORMAL, STATUS_STALE)
                STATUS_STALE -> setOf(STATUS_STALE, STATUS_NORMAL)
                else -> emptySet()
            }
            require(status in allowed) { "Invalid tool status transition: ${tool.status} -> $status" }
            check(db.update(
                "tool",
                ContentValues().apply { put("status", status) },
                "id=? AND status=?",
                arrayOf(id.toString(), tool.status),
            ) == 1) { "Tool status changed concurrently" }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    internal data class HealthSample(val file: File, val expectedSha256: String, val storedPath: String)

    internal fun builtInHealthSample(id: Long): HealthSample? {
        val metadata = helper.readableDatabase.query(
            "tool", arrayOf("sample_path", "expected_sha256"),
            "id=? AND builtin=1 AND status=?", arrayOf(id.toString(), STATUS_NORMAL),
            null, null, null,
        ).use { cursor ->
            if (!cursor.moveToFirst() || cursor.isNull(0) || cursor.isNull(1)) return null
            cursor.getString(0) to cursor.getString(1)
        }
        val (path, digest) = metadata
        if (!HEALTH_DIGEST.matches(digest)) return null
        return try {
            val root = toolsDirectory.canonicalFile.toPath()
            val stored = File(path)
            if (!stored.isAbsolute) return null
            val file = stored.canonicalFile
            if (!file.toPath().startsWith(root) || !file.isFile || !file.canRead()) return null
            HealthSample(file, digest, path)
        } catch (_: java.io.IOException) {
            null
        } catch (_: SecurityException) {
            null
        }
    }

    internal fun recordBuiltInHealth(tool: Tool, sample: HealthSample?, matched: Boolean): Boolean {
        val outcome = if (matched) "success_count=success_count+1"
            else "failure_count=failure_count+1, status='stale'"
        val sampleSelection = if (sample == null) "" else " AND sample_path=? AND expected_sha256=?"
        return helper.writableDatabase.compileStatement(
            "UPDATE tool SET use_count=use_count+1, $outcome " +
                "WHERE id=? AND builtin=1 AND status=? AND script_path=?$sampleSelection"
        ).use { statement ->
            statement.bindLong(1, tool.id)
            statement.bindString(2, STATUS_NORMAL)
            statement.bindString(3, tool.scriptPath)
            if (sample != null) {
                statement.bindString(4, sample.storedPath)
                statement.bindString(5, sample.expectedSha256)
            }
            statement.executeUpdateDelete() == 1
        }
    }

    fun recordUse(id: Long, succeeded: Boolean, at: String) {
        require(at.matches(ISO_UTC_PATTERN) && runCatching { java.time.Instant.parse(at) }.isSuccess) {
            "Usage timestamp must be normalized ISO UTC"
        }
        val countColumn = if (succeeded) "success_count" else "failure_count"
        val statement = helper.writableDatabase.compileStatement(
            "UPDATE tool SET last_used=CASE WHEN last_used IS NULL OR julianday(last_used) < julianday(?) " +
                "THEN ? ELSE last_used END, use_count=use_count+1, $countColumn=$countColumn+1 WHERE id=?",
        )
        val changed = statement.use {
            it.bindString(1, at)
            it.bindString(2, at)
            it.bindLong(3, id)
            it.executeUpdateDelete()
        }
        if (changed != 1) throw NoSuchElementException("Unknown tool: $id")
    }

    private fun ensurePrivateToolsDirectory(): File {
        val directory = toolsDirectory.canonicalFile
        if (!directory.exists()) require(directory.mkdirs()) { "Cannot create private tools directory" }
        require(directory.isDirectory) { "Tools path is not a directory" }
        return directory
    }

    private fun Cursor.toTool(): Tool {
        val extensions = JSONArray(getString(getColumnIndexOrThrow("extensions_json")))
        return Tool(
            id = getLong(getColumnIndexOrThrow("id")),
            name = getString(getColumnIndexOrThrow("name")),
            extensions = (0 until extensions.length()).map { extensions.getString(it) },
            description = getString(getColumnIndexOrThrow("description")),
            scriptPath = getString(getColumnIndexOrThrow("script_path")),
            status = getString(getColumnIndexOrThrow("status")),
            lastUsed = getString(getColumnIndexOrThrow("last_used")),
            useCount = getInt(getColumnIndexOrThrow("use_count")),
            successCount = getInt(getColumnIndexOrThrow("success_count")),
            failureCount = getInt(getColumnIndexOrThrow("failure_count")),
            builtin = getInt(getColumnIndexOrThrow("builtin")) != 0,
        )
    }

    companion object {
        const val STATUS_PENDING = "pending"
        const val STATUS_NORMAL = "normal"
        const val STATUS_STALE = "stale"
        private val HEALTH_DIGEST = Regex("[a-f0-9]{64}")
        private val STATUSES = setOf(STATUS_PENDING, STATUS_NORMAL, STATUS_STALE)
        private val EXTENSION_PATTERN = Regex("[a-z0-9][a-z0-9+_-]{0,31}")
        private val ISO_UTC_PATTERN = Regex("\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}(?:\\.\\d+)?Z")
        private val TOOL_COLUMNS = arrayOf(
            "id", "name", "extensions_json", "description", "script_path", "status", "last_used",
            "use_count", "success_count", "failure_count", "builtin",
        )
    }
}
