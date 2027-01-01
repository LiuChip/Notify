package com.example.qqaihelper.data

import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import com.example.qqaihelper.data.Action
import java.util.UUID
import org.json.JSONArray

/** Durable, bounded notification processing journal used by the in-memory worker queue. */
class NotificationProcessingStore(private val helper: SQLiteOpenHelper) {
    data class Entry(
        val id: String,
        val request: AnalysisRequest,
        val status: Status,
        val attempt: Int,
        val itemIds: List<Long>,
        val draftId: Long?,
        val errorKind: String?,
        val createdAt: String,
        val updatedAt: String,
        val candidateCount: Int
    )

    enum class Status {
        FILTERED, QUEUED, RUNNING, WAITING_MODEL, WAITING_CONFIRMATION, SUCCEEDED, IGNORED, FAILED, RECOVERABLE, CANCELLED
    }

    fun enqueue(request: AnalysisRequest, now: Long): String {
        val id = UUID.randomUUID().toString()
        val timestamp = ScheduleTime.iso(now)
        val db = helper.writableDatabase
        db.inTransaction {
            val active = db.rawQuery(
                "SELECT COUNT(*) FROM notification_processing WHERE status IN ('QUEUED','RUNNING','WAITING_MODEL')", null
            ).use { if (it.moveToFirst()) it.getInt(0) else MAX_PENDING }
            val accepted = active < MAX_PENDING
            db.insertOrThrow("notification_processing", null, ContentValues().apply {
                put("id", id)
                put("source_app", request.sourceApp)
                put("source_sender", request.sourceSender)
                put("raw_content", request.rawContent)
                put("document_uri", request.documentUri)
                put("status", if (accepted) Status.QUEUED.name else Status.FAILED.name)
                if (accepted) putNull("error_kind") else put("error_kind", "QueueFull")
                put("created_at", timestamp)
                put("updated_at", timestamp)
            })
        }
        cleanup(now)
        return id
    }

    /** Persists that the rule filter dropped a notification without retaining its body. */
    fun recordFiltered(sourceApp: String, sender: String?, now: Long) =
        recordDisposition(sourceApp, sender, Status.FILTERED, null, now)

    fun recordIgnored(sourceApp: String, sender: String?, reason: String, now: Long) =
        recordDisposition(sourceApp, sender, Status.IGNORED, reason, now)

    private fun recordDisposition(sourceApp: String, sender: String?, status: Status, reason: String?, now: Long) {
        val timestamp = ScheduleTime.iso(now)
        helper.writableDatabase.insertOrThrow("notification_processing", null, ContentValues().apply {
            put("id", UUID.randomUUID().toString())
            put("source_app", sourceApp)
            if (sender == null) putNull("source_sender") else put("source_sender", sender)
            put("raw_content", "")
            put("status", status.name)
            if (reason == null) putNull("error_kind") else put("error_kind", reason)
            put("created_at", timestamp)
            put("updated_at", timestamp)
        })
        cleanup(now)
    }

    fun transition(
        id: String,
        status: Status,
        now: Long,
        attempt: Int? = null,
        itemIds: List<Long> = emptyList(),
        draftId: Long? = null,
        errorKind: String? = null,
    ) {
        val values = ContentValues().apply {
            put("status", status.name)
            put("updated_at", ScheduleTime.iso(now))
            attempt?.let { put("attempt", it) }
            put("item_ids_json", JSONArray(itemIds).toString())
            if (draftId == null) putNull("draft_id") else put("draft_id", draftId)
            if (errorKind == null) putNull("error_kind") else put("error_kind", errorKind)
        }
        helper.writableDatabase.update(
            "notification_processing", values,
            "id = ? AND status NOT IN ('FILTERED','SUCCEEDED','IGNORED','WAITING_CONFIRMATION')", arrayOf(id)
        )
    }

    fun get(id: String): Entry? = helper.readableDatabase.rawQuery(
        "$SELECT_COLUMNS WHERE id = ?", arrayOf(id)
    ).use { cursor -> if (cursor.moveToFirst()) cursor.toEntry() else null }

    fun listRecent(limit: Int = MAX_RECORDS): List<Entry> {
        require(limit in 1..MAX_RECORDS)
        return helper.readableDatabase.rawQuery(
            "$SELECT_COLUMNS ORDER BY created_at DESC,id DESC LIMIT ?", arrayOf(limit.toString())
        ).use { cursor -> buildList { while (cursor.moveToNext()) add(cursor.toEntry()) } }
    }

    fun listRecoverable(): List<Entry> = helper.readableDatabase.rawQuery(
        "$SELECT_COLUMNS WHERE status IN ('QUEUED','RUNNING','WAITING_MODEL','WAITING_CONFIRMATION','RECOVERABLE') ORDER BY created_at,id",
        null
    ).use { cursor -> buildList { while (cursor.moveToNext()) add(cursor.toEntry()) } }

    /** Atomically claims a retryable record so two UI actions cannot enqueue it twice. */
    fun prepareRetry(id: String, now: Long): Entry? {
        val statement = helper.writableDatabase.compileStatement(
            "UPDATE notification_processing SET status='QUEUED',item_ids_json='[]',draft_id=NULL,error_kind=NULL," +
                "candidate_count=1,updated_at=? " +
                "WHERE id=? AND status IN ('FAILED','RECOVERABLE','WAITING_MODEL') " +
                // WAITING_MODEL already occupies a slot. All other retries must atomically claim one.
                "AND (status='WAITING_MODEL' OR (SELECT COUNT(*) FROM notification_processing " +
                "WHERE status IN ('QUEUED','RUNNING','WAITING_MODEL')) < ?)"
        )
        statement.bindString(1, ScheduleTime.iso(now))
        statement.bindString(2, id)
        statement.bindLong(3, MAX_PENDING.toLong())
        return if (statement.executeUpdateDelete() == 1) get(id) else null
    }

    fun markRunning(id: String, now: Long) {
        val statement = helper.writableDatabase.compileStatement(
            "UPDATE notification_processing SET status='RUNNING',attempt=attempt+1,updated_at=? WHERE id=? AND status='QUEUED'"
        )
        statement.bindString(1, ScheduleTime.iso(now))
        statement.bindString(2, id)
        check(statement.executeUpdateDelete() == 1) { "Notification work was no longer queued" }
    }

    /** Process death never implies permission to replay an operation whose outcome is uncertain. */
    fun markInterrupted(now: Long) {
        helper.writableDatabase.execSQL(
            "UPDATE notification_processing SET status='RECOVERABLE',updated_at=? WHERE status IN ('QUEUED','RUNNING','WAITING_MODEL')",
            arrayOf(ScheduleTime.iso(now))
        )
    }

    /** Called inside the same SQLite transaction that creates items or drafts. */
    fun markApplied(
        db: SQLiteDatabase,
        id: String,
        result: AnalysisResult,
        now: Long,
        candidateCount: Int? = null,
    ) {
        require(candidateCount == null || candidateCount >= 0)
        val status = when {
            result.draftId != null -> Status.WAITING_CONFIRMATION
            result.itemIds.isNotEmpty() -> Status.SUCCEEDED
            result.decision.action == Action.IGNORE -> Status.IGNORED
            else -> Status.SUCCEEDED
        }
        val updated = db.update("notification_processing", ContentValues().apply {
            put("status", status.name)
            put("item_ids_json", JSONArray(result.itemIds).toString())
            if (result.draftId == null) putNull("draft_id") else put("draft_id", result.draftId)
            putNull("error_kind")
            candidateCount?.let { put("candidate_count", it) }
            put("updated_at", ScheduleTime.iso(now))
        }, "id = ?", arrayOf(id))
        check(updated == 1) { "Notification processing record is missing" }
    }

    internal fun recordCandidateCount(db: SQLiteDatabase, id: String, candidateCount: Int) {
        require(candidateCount >= 0)
        check(db.update("notification_processing", ContentValues().apply {
            put("candidate_count", candidateCount)
        }, "id=?", arrayOf(id)) == 1) { "Notification processing record is missing" }
    }

    internal fun reviewCandidate(db: SQLiteDatabase, id: String, items: List<Long>, next: Long?, now: Long) {
        val status = when {
            next != null -> Status.WAITING_CONFIRMATION
            items.isNotEmpty() -> Status.SUCCEEDED
            else -> Status.IGNORED
        }
        db.update("notification_processing", ContentValues().apply {
            put("status", status.name)
            put("item_ids_json", JSONArray(items).toString())
            if (next == null) putNull("draft_id") else put("draft_id", next)
            put("updated_at", ScheduleTime.iso(now))
        }, "id=? AND status='WAITING_CONFIRMATION'", arrayOf(id))
    }

    fun cleanup(now: Long, retentionDays: Long = RETENTION_DAYS, maxRecords: Int = MAX_RECORDS) {
        require(retentionDays > 0 && maxRecords in 1..MAX_RECORDS)
        val db = helper.writableDatabase
        val cutoff = ScheduleTime.iso(now - retentionDays * 86_400_000L)
        db.delete(
            "notification_processing",
            "updated_at < ? AND status NOT IN ('QUEUED','RUNNING','WAITING_MODEL')",
            arrayOf(cutoff)
        )
        val excess = db.rawQuery("SELECT COUNT(*) - ? FROM notification_processing", arrayOf(maxRecords.toString())).use {
            if (it.moveToFirst()) it.getInt(0).coerceAtLeast(0) else 0
        }
        repeat(excess) {
            val oldest = db.rawQuery(
                "SELECT id FROM notification_processing WHERE status NOT IN ('QUEUED','RUNNING','WAITING_MODEL') ORDER BY updated_at,id LIMIT 1",
                null
            ).use { if (it.moveToFirst()) it.getString(0) else null } ?: return
            db.delete("notification_processing", "id = ?", arrayOf(oldest))
        }
    }

    private fun android.database.Cursor.toEntry(): Entry =
        Entry(
            id = getString(0),
            request = AnalysisRequest(InputSource.NOTIFICATION, getString(3), getString(1), getString(2), if (isNull(4)) null else getString(4)),
            status = runCatching { Status.valueOf(getString(5)) }.getOrDefault(Status.RECOVERABLE),
            attempt = getInt(6),
            itemIds = runCatching { JSONArray(getString(7)).let { array -> (0 until array.length()).map(array::getLong) } }.getOrDefault(emptyList()),
            draftId = if (isNull(8)) null else getLong(8),
            errorKind = if (isNull(9)) null else getString(9),
            createdAt = getString(10),
            updatedAt = getString(11),
            candidateCount = getInt(12)
        )

    companion object {
        private const val RETENTION_DAYS = 14L
        const val MAX_RECORDS = 200
        const val MAX_PENDING = 64
        private const val SELECT_COLUMNS = "SELECT id,source_app,source_sender,raw_content,document_uri,status,attempt,item_ids_json,draft_id,error_kind,created_at,updated_at,candidate_count FROM notification_processing"
    }
}
