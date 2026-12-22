package com.example.qqaihelper.tools

import android.content.ContentValues
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import java.io.File
import java.nio.ByteBuffer
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.StandardOpenOption
import java.nio.file.StandardCopyOption
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import org.json.JSONArray

/** Persistent metadata and private source storage for document tools. */
class ToolRepository(
    private val helper: SQLiteOpenHelper,
    private val toolsDirectory: File,
    private val catalogCapacity: Int = DEFAULT_CATALOG_CAPACITY,
) {
    init { require(catalogCapacity > 0) { "Catalog capacity must be positive" } }
    /** Test-only failure injection for the coordinated DB/filesystem deletion transaction. */
    internal var deletionFailureInjector: ((String) -> Unit)? = null

    /**
     * Linearizes a third-party process start with status changes. The database write lock is held
     * only while checking the row and synchronously spawning the process, never while it runs.
     */
    internal fun <T> startIfNormal(id: Long, extension: String, start: () -> T): T {
        val db = helper.writableDatabase
        db.beginTransaction()
        try {
            val tool = get(id)
            if (tool == null || tool.builtin || tool.status != STATUS_NORMAL ||
                extension !in tool.extensions || approvalFor(id) == null) {
                throw DocumentToolUnavailableException(extension)
            }
            val result = start()
            db.setTransactionSuccessful()
            return result
        } finally {
            db.endTransaction()
        }
    }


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
        val predecessorId: Long?,
        val recoveryReason: String?,
    )

    data class Approval(val approvedBy: String, val approvedAt: String)

    enum class Lifecycle { IMPORTED, PENDING_REVIEW, APPROVED, ENABLED, DISABLED, UPDATING, FAILED, DELETED }
    data class Dependency(val name: String, val version: String, val sharedBy: Set<Long>)

    fun lifecycle(tool: Tool): Lifecycle = when (tool.status) {
        STATUS_PENDING -> Lifecycle.PENDING_REVIEW
        STATUS_NORMAL -> if (tool.builtin) Lifecycle.ENABLED else Lifecycle.APPROVED
        STATUS_STALE -> Lifecycle.FAILED
        STATUS_REJECTED -> Lifecycle.DISABLED
        else -> Lifecycle.IMPORTED
    }

    /** Shared pip packages are app-wide. Removing a tool never uninstalls a dependency. */
    fun dependencyDirectory(): File = File(toolsDirectory.parentFile, "pip-packages").canonicalFile

    fun dependencyBytes(): Long {
        val root = dependencyDirectory()
        return if (!root.exists()) 0L else root.walkTopDown().filter(File::isFile).sumOf(File::length)
    }

    internal data class PendingReview(val tool: Tool, val source: String)

    private fun normalizeExtensions(extensions: List<String>): List<String> {
        val normalized = extensions.map { it.trim().removePrefix(".").lowercase() }
            .filter(String::isNotEmpty).distinct()
        require(normalized.isNotEmpty()) { "At least one extension is required" }
        require(normalized.all { it.matches(EXTENSION_PATTERN) }) { "Invalid file extension" }
        return normalized
    }

    private fun insertTool(
        db: android.database.sqlite.SQLiteDatabase,
        name: String,
        extensions: List<String>,
        description: String,
        source: String,
        predecessorId: Long?,
    ): Long {
        val directory = ensurePrivateToolsDirectory()
        val values = ContentValues().apply {
            put("name", name.trim())
            put("extensions_json", JSONArray(extensions).toString())
            put("description", description.trim().lineSequence().firstOrNull().orEmpty())
            put("script_path", "")
            put("status", STATUS_PENDING)
            put("builtin", 0)
            if (predecessorId != null) put("predecessor_id", predecessorId)
        }
        var file: File? = null
        var staging: File? = null
        try {
            val id = db.insertOrThrow("tool", null, values)
            file = File(directory, "$id.py")
            staging = File(directory, "$id.py.tmp")
            staging.writeText(source, Charsets.UTF_8)
            check(staging.renameTo(file)) { "Could not atomically store tool source" }
            val canonical = file.canonicalFile
            require(canonical.parentFile == directory) { "Tool source escaped private directory" }
            file.setExecutable(false, false)
            check(db.update("tool", ContentValues().apply { put("script_path", canonical.path) }, "id=?", arrayOf(id.toString())) == 1)
            return id
        } catch (error: Throwable) {
            file?.delete()
            staging?.delete()
            throw error
        }
    }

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
        val normalizedExtensions = normalizeExtensions(extensions)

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

    fun createReplacement(
        predecessorId: Long,
        extensions: List<String>,
        description: String,
        source: String,
    ): Tool {
        require(description.isNotBlank()) { "Tool description must not be blank" }
        require(source.isNotBlank()) { "Tool source must not be blank" }
        val db = helper.writableDatabase
        db.beginTransaction()
        try {
            val predecessor = get(predecessorId) ?: throw NoSuchElementException("Unknown tool: $predecessorId")
            check(predecessor.status == STATUS_STALE) { "Predecessor must be stale" }
            val normalized = normalizeExtensions(extensions)
            check(predecessor.extensions == normalized) { "Replacement extensions must match predecessor" }
            check(db.rawQuery("SELECT 1 FROM tool WHERE predecessor_id=? AND approved_at IS NOT NULL AND approved_by IS NOT NULL LIMIT 1", arrayOf(predecessorId.toString())).use { !it.moveToFirst() }) {
                "Predecessor already has an approved replacement"
            }
            check(!hasActiveVersion(db, predecessor.name)) {
                "Another version is already active"
            }
            val id = insertTool(db, predecessor.name, normalized, description, source, predecessorId)
            val created = get(id) ?: error("Inserted replacement could not be loaded")
            db.setTransactionSuccessful()
            return created
        } finally {
            db.endTransaction()
        }
    }

    internal data class ReplacementReview(
        val candidate: Tool,
        val predecessor: Tool,
        val source: String,
        val predecessorSource: String?,
    )

    internal fun canReviewReplacement(candidate: Tool): Boolean {
        if (candidate.status != STATUS_PENDING) return false
        val predecessor = candidate.predecessorId?.let(::get) ?: return false
        return replacementEligibilityError(helper.readableDatabase, candidate, predecessor) == null
    }

    internal fun reviewReplacement(candidateId: Long): ReplacementReview {
        val candidate = checkNotNull(get(candidateId)) { "Replacement no longer exists" }
        val predecessorId = checkNotNull(candidate.predecessorId) { "Tool is not a replacement" }
        val predecessor = checkNotNull(get(predecessorId)) { "Predecessor no longer exists" }
        replacementEligibilityError(helper.readableDatabase, candidate, predecessor)?.let { error(it) }
        return ReplacementReview(candidate, predecessor, readReviewSource(candidate), readPredecessorSource(predecessor))
    }

    private fun readPredecessorSource(tool: Tool): String? = try {
        readReviewSource(tool)
    } catch (_: java.io.IOException) {
        null
    } catch (_: IllegalStateException) {
        null
    } catch (_: SecurityException) {
        null
    }

    private fun replacementEligibilityError(db: SQLiteDatabase, candidate: Tool, predecessor: Tool): String? {
        if (candidate.status != STATUS_PENDING || predecessor.status != STATUS_STALE) {
            return "Replacement is no longer approvable"
        }
        if (candidate.name != predecessor.name || candidate.extensions != predecessor.extensions) {
            return "Replacement no longer matches predecessor"
        }
        val hasApprovedReplacement = db.rawQuery(
            "SELECT 1 FROM tool WHERE predecessor_id=? AND approved_at IS NOT NULL AND approved_by IS NOT NULL LIMIT 1",
            arrayOf(predecessor.id.toString()),
        ).use { it.moveToFirst() }
        if (hasApprovedReplacement) return "Predecessor already has an approved replacement"

        return if (hasActiveVersion(db, candidate.name)) "Another version is already active" else null
    }

    private fun hasActiveVersion(db: SQLiteDatabase, name: String): Boolean = db.rawQuery(
        "SELECT 1 FROM tool WHERE name=? AND status=? LIMIT 1",
        arrayOf(name, STATUS_NORMAL),
    ).use { it.moveToFirst() }

    internal fun readManualRepairSource(toolId: Long): String {
        val tool = get(toolId) ?: throw NoSuchElementException("Unknown tool: $toolId")
        check(!tool.builtin && tool.status == STATUS_STALE) { "Only stale third-party tools can be edited" }
        return readReviewSource(tool)
    }

    private fun readReviewSource(tool: Tool): String {
        val directory = toolsDirectory.canonicalFile
        val file = if (tool.builtin) File(tool.scriptPath) else File(directory, "${tool.id}.py")
        val path = file.toPath()
        check(file.path == tool.scriptPath && file.parentFile == directory && file.canonicalFile == file &&
            Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) { "Replacement source is unavailable" }
        val bytes = Files.newInputStream(path, StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS).use { input ->
            val buffer = ByteArray(MAX_REVIEW_SOURCE_BYTES + 1)
            var size = 0
            while (size < buffer.size) {
                val count = input.read(buffer, size, buffer.size - size)
                if (count < 0) break
                size += count
            }
            check(size in 1 until buffer.size) { "Replacement source is outside the review size limit" }
            ByteBuffer.wrap(buffer, 0, size)
        }
        return Charsets.UTF_8.newDecoder().decode(bytes).toString().also { source ->
            check(source.isNotBlank() && source.none { it.isISOControl() && it !in "\n\r\t" }) {
                "Replacement source cannot be displayed safely"
            }
        }
    }

    internal fun approveReviewedReplacement(review: ReplacementReview, approvedBy: String, approvedAt: String) =
        approveReplacement(review.candidate.id, approvedBy, approvedAt, review)

    fun approveReplacement(candidateId: Long, approvedBy: String, approvedAt: String) =
        approveReplacement(candidateId, approvedBy, approvedAt, null)

    private fun approveReplacement(candidateId: Long, approvedBy: String, approvedAt: String, review: ReplacementReview?) {
        require(approvedBy.isNotBlank()) { "Approval actor must not be blank" }
        require(approvedAt.matches(ISO_UTC_PATTERN) && runCatching { java.time.Instant.parse(approvedAt) }.isSuccess) {
            "Approval timestamp must be normalized ISO UTC"
        }
        val db = helper.writableDatabase
        db.beginTransaction()
        try {
            val candidate = get(candidateId) ?: throw NoSuchElementException("Unknown tool: $candidateId")
            val predecessorId = candidate.predecessorId ?: throw IllegalArgumentException("Tool is not a replacement")
            val predecessor = get(predecessorId) ?: throw IllegalStateException("Predecessor does not exist")
            replacementEligibilityError(db, candidate, predecessor)?.let { error(it) }
            if (review != null) {
                check(candidate == review.candidate && predecessor == review.predecessor &&
                    readReviewSource(candidate) == review.source &&
                    readPredecessorSource(predecessor) == review.predecessorSource) {
                    "Replacement changed since review"
                }
            }
            check(db.update("tool", ContentValues().apply {
                put("status", STATUS_NORMAL)
                put("approved_by", approvedBy.trim())
                put("approved_at", approvedAt)
            }, "id=? AND status=? AND predecessor_id=?", arrayOf(candidateId.toString(), STATUS_PENDING, predecessorId.toString())) == 1) {
                "Replacement changed concurrently"
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    internal fun reviewPending(id: Long): PendingReview {
        val tool = get(id) ?: throw NoSuchElementException("Unknown tool: $id")
        check(!tool.builtin && tool.status == STATUS_PENDING && tool.predecessorId == null) {
            "Only new pending third-party tools can be reviewed here"
        }
        return PendingReview(tool, readReviewSource(tool))
    }

    internal fun approvePending(review: PendingReview, approvedBy: String, approvedAt: String) {
        require(approvedBy.isNotBlank()) { "Approval actor must not be blank" }
        require(approvedAt.matches(ISO_UTC_PATTERN) && runCatching { java.time.Instant.parse(approvedAt) }.isSuccess) {
            "Approval time must be ISO-8601 UTC"
        }
        val db = helper.writableDatabase
        db.beginTransaction()
        try {
            val current = get(review.tool.id) ?: throw NoSuchElementException("Tool no longer exists")
            check(!current.builtin && current.status == STATUS_PENDING && current.predecessorId == null) {
                "Tool is no longer pending review"
            }
            check(current.name == review.tool.name && current.extensions == review.tool.extensions &&
                current.description == review.tool.description && readReviewSource(current) == review.source) {
                "Tool changed since review"
            }
            val conflict = listByLru().any { other ->
                other.id != current.id && other.status == STATUS_NORMAL && other.extensions.any(current.extensions::contains)
            }
            check(!conflict) { "A normal tool already handles one of these extensions" }
            check(db.update("tool", ContentValues().apply {
                put("status", STATUS_NORMAL)
                put("approved_by", approvedBy.trim())
                put("approved_at", approvedAt)
            }, "id=? AND status=? AND predecessor_id IS NULL AND builtin=0",
                arrayOf(current.id.toString(), STATUS_PENDING)) == 1) { "Tool changed concurrently" }
            db.insertOrThrow("audit_log", null, ContentValues().apply {
                put("action", "tool_approved")
                put("reason", "tool_id=${current.id}")
                put("created_at", approvedAt)
            })
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    internal fun rejectPending(review: PendingReview, rejectedBy: String, rejectedAt: String) {
        require(rejectedBy.isNotBlank()) { "Rejection actor must not be blank" }
        require(rejectedAt.matches(ISO_UTC_PATTERN) && runCatching { java.time.Instant.parse(rejectedAt) }.isSuccess) {
            "Rejection time must be ISO-8601 UTC"
        }
        val db = helper.writableDatabase
        db.beginTransaction()
        try {
            val current = get(review.tool.id) ?: throw NoSuchElementException("Tool no longer exists")
            check(!current.builtin && current.status == STATUS_PENDING && current.predecessorId == null) {
                "Tool is no longer pending review"
            }
            check(current.name == review.tool.name && current.extensions == review.tool.extensions &&
                readReviewSource(current) == review.source) { "Tool changed since review" }
            check(db.update("tool", ContentValues().apply { put("status", STATUS_REJECTED) },
                "id=? AND status=? AND predecessor_id IS NULL AND builtin=0",
                arrayOf(current.id.toString(), STATUS_PENDING)) == 1) { "Tool changed concurrently" }
            db.insertOrThrow("audit_log", null, ContentValues().apply {
                put("action", "tool_rejected")
                put("reason", "tool_id=${current.id};rejected_by=${rejectedBy.trim()}")
                put("created_at", rejectedAt)
            })
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    fun approvalFor(id: Long): Approval? = helper.readableDatabase.query(
        "tool", arrayOf("approved_by", "approved_at"), "id=?", arrayOf(id.toString()), null, null, null,
    ).use { cursor ->
        if (!cursor.moveToFirst() || cursor.isNull(0) || cursor.isNull(1)) null
        else Approval(cursor.getString(0), cursor.getString(1))
    }

    fun listByName(name: String): List<Tool> = helper.readableDatabase.query(
        "tool", TOOL_COLUMNS, "name=?", arrayOf(name.trim()), null, null, "id DESC",
    ).use { cursor -> buildList { while (cursor.moveToNext()) add(cursor.toTool()) } }

    fun get(id: Long): Tool? = helper.readableDatabase.query(
        "tool", TOOL_COLUMNS, "id=?", arrayOf(id.toString()), null, null, null,
    ).use { cursor -> if (cursor.moveToFirst()) cursor.toTool() else null }

    internal fun thirdPartyLineageCount(toolId: Long): Int {
        val root = get(toolId) ?: return 0
        if (root.builtin) return 0
        return helper.readableDatabase.rawQuery(
            "WITH RECURSIVE lineage(id) AS (" +
                "SELECT id FROM tool WHERE id=? UNION " +
                "SELECT parent.id FROM tool parent JOIN tool child ON child.predecessor_id=parent.id " +
                    "JOIN lineage ON lineage.id=child.id UNION " +
                "SELECT child.id FROM tool child JOIN lineage ON child.predecessor_id=lineage.id" +
                ") SELECT COUNT(*) FROM tool JOIN lineage USING(id) WHERE builtin=0",
            arrayOf(toolId.toString()),
        ).use { cursor -> if (cursor.moveToFirst()) cursor.getInt(0) else 0 }
    }

    /** Deletes the full predecessor-linked lineage around a user-selected third-party version. */
    internal fun deleteThirdPartyLineage(toolId: Long, expectedVersionCount: Int? = null): Int {
        val db = helper.writableDatabase
        val directory = ensurePrivateToolsDirectory()
        val moved = mutableListOf<Pair<File, File>>()
        var archive: File? = null
        var chain = emptyList<Tool>()
        var rows = emptyList<ContentValues>()
        val result = runCatching {
            db.beginTransaction()
            try {
                val root = get(toolId) ?: throw NoSuchElementException("Unknown tool: $toolId")
                check(!root.builtin) { "Built-in tools cannot be deleted" }
                chain = db.rawQuery(
                    "WITH RECURSIVE lineage(id) AS (" +
                        "SELECT id FROM tool WHERE id=? UNION " +
                        "SELECT parent.id FROM tool parent JOIN tool child ON child.predecessor_id=parent.id " +
                            "JOIN lineage ON lineage.id=child.id UNION " +
                        "SELECT child.id FROM tool child JOIN lineage ON child.predecessor_id=lineage.id" +
                        ") SELECT tool.* FROM tool JOIN lineage USING(id) ORDER BY tool.id",
                    arrayOf(toolId.toString()),
                ).use { cursor ->
                    val captured = mutableListOf<Tool>()
                    val originals = mutableListOf<ContentValues>()
                    while (cursor.moveToNext()) {
                        captured += cursor.toTool()
                        originals += cursor.toContentValues()
                    }
                    rows = originals
                    captured
                }
                check(chain.isNotEmpty() && chain.none { it.builtin }) { "Built-in versions cannot be deleted" }
                expectedVersionCount?.let { expected ->
                    check(chain.size == expected) { "Tool lineage changed after confirmation" }
                }

                val archiveFile = File(directory, ".lineage-${UUID.randomUUID()}.zip")
                archive = archiveFile
                val archiveSources = mutableListOf<Pair<Tool, File>>()
                chain.forEachIndexed { index, tool ->
                    val expected = File(directory, "${tool.id}.py")
                    check(File(tool.scriptPath).absoluteFile == expected.absoluteFile && tool.scriptPath == expected.canonicalPath) {
                        "Tool source is outside the private tools directory"
                    }
                    val sourcePath = expected.toPath()
                    check(!Files.isSymbolicLink(sourcePath)) { "Tool source cannot be a symbolic link" }
                    if (Files.exists(sourcePath, LinkOption.NOFOLLOW_LINKS)) {
                        check(Files.isRegularFile(sourcePath, LinkOption.NOFOLLOW_LINKS)) { "Tool source is not a regular file" }
                        archiveSources += tool to expected
                    }
                    deletionFailureInjector?.invoke("after_source_validation:$index")
                }
                ZipOutputStream(archiveFile.outputStream().buffered()).use { zip ->
                    archiveSources.forEach { (tool, source) ->
                        zip.putNextEntry(ZipEntry("${tool.id}.py"))
                        Files.newInputStream(source.toPath(), LinkOption.NOFOLLOW_LINKS).use { it.copyTo(zip) }
                        zip.closeEntry()
                    }
                }
                chain.forEachIndexed { index, tool ->
                    val original = File(directory, "${tool.id}.py")
                    if (Files.exists(original.toPath(), LinkOption.NOFOLLOW_LINKS)) {
                        val tombstone = File(directory, ".${tool.id}.${UUID.randomUUID()}.delete")
                        Files.move(original.toPath(), tombstone.toPath(), StandardCopyOption.ATOMIC_MOVE)
                        moved += original to tombstone
                    }
                    deletionFailureInjector?.invoke("after_source_rename:$index")
                }
                chain.forEach { tool ->
                    check(db.delete("tool", "id=? AND builtin=0", arrayOf(tool.id.toString())) == 1) {
                        "Tool lineage changed concurrently"
                    }
                }
                deletionFailureInjector?.invoke("after_db_mutation")
                db.setTransactionSuccessful()
            } finally {
                db.endTransaction()
            }

            // Tombstones are still recoverable from the archive until all cleanup succeeds.
            moved.forEachIndexed { index, (_, tombstone) ->
                Files.delete(tombstone.toPath())
                deletionFailureInjector?.invoke("during_tombstone_cleanup:$index")
            }
            Files.delete(checkNotNull(archive).toPath())
            chain.size
        }
        if (result.isSuccess) return result.getOrThrow()

        val failure = result.exceptionOrNull()!!
        val databaseRestoreFailure = runCatching { restoreDeletedRows(db, rows) }.exceptionOrNull()
        val sourceRestoreFailure = runCatching { restoreLineageSources(moved, archive) }.exceptionOrNull()
        if (databaseRestoreFailure == null && sourceRestoreFailure == null) {
            archive?.let { runCatching { Files.deleteIfExists(it.toPath()) } }
        } else {
            databaseRestoreFailure?.let(failure::addSuppressed)
            sourceRestoreFailure?.let(failure::addSuppressed)
            // Preserve the only source backup if rollback is incomplete so it can be recovered.
        }
        throw failure
    }

    private fun restoreDeletedRows(db: SQLiteDatabase, rows: List<ContentValues>) {
        if (rows.isEmpty()) return
        db.beginTransaction()
        try {
            rows.sortedBy { it.getAsLong("id") }.forEach { row ->
                if (db.update("tool", row, "id=?", arrayOf(row.getAsString("id"))) == 0) {
                    db.insertOrThrow("tool", null, row)
                }
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    private fun restoreLineageSources(moved: List<Pair<File, File>>, archive: File?) {
        val zipFile = archive?.takeIf { Files.exists(it.toPath(), LinkOption.NOFOLLOW_LINKS) }
        moved.forEach { (original, tombstone) ->
            if (Files.exists(original.toPath(), LinkOption.NOFOLLOW_LINKS)) return@forEach
            if (Files.exists(tombstone.toPath(), LinkOption.NOFOLLOW_LINKS)) {
                Files.move(tombstone.toPath(), original.toPath(), StandardCopyOption.ATOMIC_MOVE)
            } else if (zipFile != null) {
                ZipInputStream(zipFile.inputStream().buffered()).use { zip ->
                    var entry = zip.nextEntry
                    while (entry != null && entry.name != original.name) entry = zip.nextEntry
                    if (entry != null) Files.newOutputStream(original.toPath(), java.nio.file.StandardOpenOption.CREATE_NEW, java.nio.file.StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS).use { zip.copyTo(it) }
                    else throw IllegalStateException("Rollback archive is missing ${original.name}")
                }
            }
        }
    }

    private fun android.database.Cursor.toContentValues(): ContentValues = ContentValues().also { values ->
        columnNames.forEachIndexed { index, name ->
            when (getType(index)) {
                android.database.Cursor.FIELD_TYPE_NULL -> values.putNull(name)
                android.database.Cursor.FIELD_TYPE_INTEGER -> values.put(name, getLong(index))
                android.database.Cursor.FIELD_TYPE_FLOAT -> values.put(name, getDouble(index))
                android.database.Cursor.FIELD_TYPE_BLOB -> values.put(name, getBlob(index))
                else -> values.put(name, getString(index))
            }
        }
    }

    fun listByLru(): List<Tool> = helper.readableDatabase.query(
        "tool", TOOL_COLUMNS, null, null, null, null,
        "CASE WHEN last_used IS NULL THEN 1 ELSE 0 END, last_used DESC, id DESC",
    ).use { cursor -> buildList { while (cursor.moveToNext()) add(cursor.toTool()) } }

    /** Return only prompt-safe descriptions for currently usable tools. */
    fun catalogDescriptions(): List<String> = helper.readableDatabase.query(
        "tool", arrayOf("extensions_json", "description"),
        "status=? AND (builtin=1 OR id IN (SELECT id FROM tool WHERE status=? AND builtin=0 " +
            "ORDER BY CASE WHEN last_used IS NULL THEN 1 ELSE 0 END, last_used DESC, id DESC LIMIT ?))",
        arrayOf(STATUS_NORMAL, STATUS_NORMAL, catalogCapacity.toString()), null, null,
        "builtin DESC, CASE WHEN last_used IS NULL THEN 1 ELSE 0 END, last_used DESC, id DESC",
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

    private fun hasNoApproval(id: Long): Boolean = helper.readableDatabase.rawQuery(
        "SELECT 1 FROM tool WHERE id=? AND approved_at IS NOT NULL AND approved_by IS NOT NULL",
        arrayOf(id.toString()),
    ).use { !it.moveToFirst() }

    /** Whether the catalog can reactivate a stale tool. */
    fun canEnable(id: Long): Boolean {
        val tool = get(id) ?: return false
        return tool.status == STATUS_STALE && tool.predecessorId == null &&
            hasNoApproval(id) && hasNoApprovedDescendant(id) &&
            !hasActiveVersion(helper.readableDatabase, tool.name)
    }

    private fun hasNoApprovedDescendant(id: Long): Boolean = helper.readableDatabase.rawQuery(
            "WITH RECURSIVE descendants(id) AS (" +
                "SELECT id FROM tool WHERE predecessor_id=? " +
                "UNION SELECT child.id FROM tool child JOIN descendants parent ON child.predecessor_id=parent.id" +
                ") SELECT 1 FROM tool WHERE id IN (SELECT id FROM descendants) " +
                "AND approved_at IS NOT NULL AND approved_by IS NOT NULL LIMIT 1",
            arrayOf(id.toString()),
        ).use { !it.moveToFirst() }

    fun setStatus(id: Long, status: String) {
        require(status in STATUSES) { "Unknown tool status: $status" }
        val db = helper.writableDatabase
        db.beginTransaction()
        try {
            val tool = get(id) ?: throw NoSuchElementException("Unknown tool: $id")
            val allowed = when (tool.status) {
                STATUS_PENDING -> setOf(STATUS_PENDING) // Approval/rejection must go through the audited review boundary.
                STATUS_NORMAL -> setOf(STATUS_NORMAL, STATUS_STALE)
                STATUS_STALE -> setOf(STATUS_STALE, STATUS_NORMAL)
                STATUS_REJECTED -> setOf(STATUS_REJECTED)
                else -> emptySet()
            }
            require(status in allowed) { "Invalid tool status transition: ${tool.status} -> $status" }
            check(status != STATUS_NORMAL || tool.predecessorId == null) {
                "Replacement tools require explicit approval"
            }
            check(status != STATUS_NORMAL || tool.status == STATUS_NORMAL || hasNoApprovedDescendant(id)) {
                "A predecessor with an approved descendant cannot be reactivated"
            }
            check(status != STATUS_NORMAL || tool.status == STATUS_NORMAL || hasNoApproval(id)) {
                "Stale approved replacements cannot be reactivated"
            }
            check(status != STATUS_NORMAL || tool.status != STATUS_STALE || !hasActiveVersion(db, tool.name)) {
                "Another version is already active"
            }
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

    /** Persist third-party execution failures; null means it became stale concurrently. */
    internal fun recordThirdPartyFailure(id: Long, reason: String): String? {
        require(reason.isNotBlank()) { "A recovery reason is required" }
        val before = checkNotNull(get(id)) { "Only active third-party tools can record execution failures" }
        check(!before.builtin && before.status != STATUS_PENDING) {
            "Only active third-party tools can record execution failures"
        }
        if (before.status == STATUS_STALE) return null
        val changed = helper.writableDatabase.compileStatement(
            "UPDATE tool SET failure_count=failure_count+1, recovery_reason=?, " +
                "status=CASE WHEN ?='sample_mismatch' OR failure_count+1>=3 THEN 'stale' ELSE status END " +
                "WHERE id=? AND builtin=0 AND status='normal'",
        ).use { statement ->
            statement.bindString(1, reason)
            statement.bindString(2, reason)
            statement.bindLong(3, id)
            statement.executeUpdateDelete()
        }
        if (changed == 0 && get(id)?.status == STATUS_STALE) return null
        check(changed == 1) { "Only active third-party tools can record execution failures" }
        return checkNotNull(get(id)).status
    }

    /** Clear the failure streak; null means the tool became stale concurrently. */
    internal fun recordThirdPartySuccess(id: Long): String? {
        val before = checkNotNull(get(id)) { "Only active third-party tools can record execution success" }
        check(!before.builtin && before.status != STATUS_PENDING) {
            "Only active third-party tools can record execution success"
        }
        if (before.status == STATUS_STALE) return null
        val changed = helper.writableDatabase.update(
            "tool",
            ContentValues().apply { put("failure_count", 0); putNull("recovery_reason") },
            "id=? AND builtin=0 AND status=?",
            arrayOf(id.toString(), STATUS_NORMAL),
        )
        if (changed == 0 && get(id)?.status == STATUS_STALE) return null
        check(changed == 1) { "Only active third-party tools can record execution success" }
        return before.status
    }

    internal fun recoveryReason(id: Long): String? = helper.readableDatabase.query(
        "tool", arrayOf("recovery_reason"), "id=?", arrayOf(id.toString()), null, null, null,
    ).use { cursor ->
        if (!cursor.moveToFirst() || cursor.isNull(0)) null else cursor.getString(0)
    }

    /** Register the APK-owned converter without resetting status or usage on restart. */
    internal fun registerDocxHealthSample(script: File, sample: File, digest: String) {
        val root = ensurePrivateToolsDirectory()
        require(script.parentFile?.canonicalFile == root && sample.parentFile?.canonicalFile == root)
        require(Files.isRegularFile(script.toPath(), LinkOption.NOFOLLOW_LINKS))
        require(Files.isRegularFile(sample.toPath(), LinkOption.NOFOLLOW_LINKS))
        require(HEALTH_DIGEST.matches(digest))
        val db = helper.writableDatabase
        db.beginTransaction()
        try {
            val metadata = ContentValues().apply {
                put("sample_path", sample.canonicalPath)
                put("expected_sha256", digest)
            }
            if (db.update("tool", metadata, "builtin=1 AND script_path=?", arrayOf(script.canonicalPath)) == 0) {
                metadata.put("builtin", 1)
                metadata.put("script_path", script.canonicalPath)
                metadata.put("name", "DOCX to Markdown")
                metadata.put("extensions_json", "[\"docx\"]")
                metadata.put("description", "Convert a Word document to Markdown locally")
                metadata.put("status", STATUS_NORMAL)
                db.insertOrThrow("tool", null, metadata)
            }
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
            val rootFile = toolsDirectory.canonicalFile
            val root = rootFile.toPath()
            val stored = File(path)
            if (!stored.isAbsolute || Files.isSymbolicLink(stored.toPath())) return null
            val file = stored.canonicalFile
            if (!file.toPath().startsWith(root) || !Files.isRegularFile(file.toPath(), LinkOption.NOFOLLOW_LINKS) || !file.canRead()) return null
            HealthSample(file, digest, path)
        } catch (_: java.io.IOException) {
            null
        } catch (_: SecurityException) {
            null
        }
    }

    internal fun recordBuiltInHealth(tool: Tool, sample: HealthSample?, matched: Boolean, executionSucceeded: Boolean): Boolean {
        // Output contract changes stale immediately; transient execution failures stale after 3 consecutive runs.
        val outcome = when {
            matched -> "success_count=success_count+1, failure_count=0"
            executionSucceeded -> "failure_count=failure_count+1, status='stale'"
            else -> "failure_count=failure_count+1, status=CASE WHEN failure_count+1>=3 THEN 'stale' ELSE status END"
        }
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
            predecessorId = getLong(getColumnIndexOrThrow("predecessor_id")).takeIf {
                !isNull(getColumnIndexOrThrow("predecessor_id"))
            },
            recoveryReason = getString(getColumnIndexOrThrow("recovery_reason")),
        )
    }

    companion object {
        internal const val MAX_REVIEW_SOURCE_BYTES = 64 * 1024
        const val DEFAULT_CATALOG_CAPACITY = 50
        const val STATUS_PENDING = "pending"
        const val STATUS_NORMAL = "normal"
        const val STATUS_STALE = "stale"
        const val STATUS_REJECTED = "rejected"
        private val HEALTH_DIGEST = Regex("[a-f0-9]{64}")
        private val STATUSES = setOf(STATUS_PENDING, STATUS_NORMAL, STATUS_STALE, STATUS_REJECTED)
        private val EXTENSION_PATTERN = Regex("[a-z0-9][a-z0-9+_-]{0,31}")
        private val ISO_UTC_PATTERN = Regex("\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}(?:\\.\\d+)?Z")
        private val TOOL_COLUMNS = arrayOf(
            "id", "name", "extensions_json", "description", "script_path", "status", "last_used",
            "use_count", "success_count", "failure_count", "builtin", "predecessor_id", "recovery_reason",
        )
    }
}
