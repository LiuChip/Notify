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
        val id = db.insertOrThrow("tool", null, values)
        val file = File(directory, "$id.py")
        val staging = File(directory, "$id.py.tmp")
        try {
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
            return get(id) ?: error("Inserted tool could not be loaded")
        } catch (error: Throwable) {
            file.delete()
            staging.delete()
            db.delete("tool", "id=?", arrayOf(id.toString()))
            throw error
        }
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
        val tool = get(id) ?: throw NoSuchElementException("Unknown tool: $id")
        val allowed = when (tool.status) {
            STATUS_PENDING -> setOf(STATUS_PENDING, STATUS_NORMAL)
            STATUS_NORMAL -> setOf(STATUS_NORMAL, STATUS_STALE)
            STATUS_STALE -> setOf(STATUS_STALE, STATUS_NORMAL)
            else -> emptySet()
        }
        require(status in allowed) { "Invalid tool status transition: ${tool.status} -> $status" }
        check(helper.writableDatabase.update(
            "tool", ContentValues().apply { put("status", status) }, "id=?", arrayOf(id.toString()),
        ) == 1)
    }

    fun recordUse(id: Long, succeeded: Boolean, at: String) {
        require(at.isNotBlank())
        val countColumn = if (succeeded) "success_count" else "failure_count"
        val changed = helper.writableDatabase.compileStatement(
            "UPDATE tool SET last_used=?, use_count=use_count+1, $countColumn=$countColumn+1 WHERE id=?",
        ).run {
            bindString(1, at)
            bindLong(2, id)
            executeUpdateDelete()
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
        private val STATUSES = setOf(STATUS_PENDING, STATUS_NORMAL, STATUS_STALE)
        private val EXTENSION_PATTERN = Regex("[a-z0-9][a-z0-9+_-]{0,31}")
        private val TOOL_COLUMNS = arrayOf(
            "id", "name", "extensions_json", "description", "script_path", "status", "last_used",
            "use_count", "success_count", "failure_count", "builtin",
        )
    }
}
