package com.example.qqaihelper.agent

import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import com.example.qqaihelper.data.ScheduleTime
import java.util.UUID

/** Durable run/checkpoint journal. Unknown side effects are surfaced as RECOVERABLE. */
class AgentRunStore(private val helper: SQLiteOpenHelper) {
    data class Run(
        val id: String, val sessionId: String?, val messageId: Long?, val status: Status,
        val checkpoint: String?, val errorKind: String?, val updatedAt: String,
    )
    enum class Status { QUEUED, RUNNING, WAITING_MODEL, WAITING_APPROVAL, EXECUTING_TOOL, SUCCEEDED, FAILED, CANCELLED, RECOVERABLE, REVIEWED }

    fun start(
        sessionId: String?, now: Long, checkpoint: String? = null,
        messageId: Long? = null, taskId: String? = null,
    ): String {
        val id = taskId ?: UUID.randomUUID().toString()
        val timestamp = ScheduleTime.iso(now)
        helper.writableDatabase.insertOrThrow("agent_run", null, ContentValues().apply {
            put("id", id); put("session_id", sessionId); put("message_id", messageId)
            put("status", Status.QUEUED.name); put("checkpoint", checkpoint); put("created_at", timestamp); put("updated_at", timestamp)
        })
        return id
    }

    fun checkpoint(id: String, status: Status, now: Long, checkpoint: String? = null, errorKind: String? = null) {
        helper.writableDatabase.update("agent_run", ContentValues().apply {
            put("status", status.name); put("checkpoint", checkpoint); put("updated_at", ScheduleTime.iso(now))
            if (errorKind == null) putNull("error_kind") else put("error_kind", errorKind)
        }, "id = ?", arrayOf(id))
    }

    fun recoverStale(now: Long, staleAfterMs: Long = 5 * 60_000L): Int = helper.writableDatabase.update(
        "agent_run", ContentValues().apply { put("status", Status.RECOVERABLE.name); put("updated_at", ScheduleTime.iso(now)) },
        "status IN ('QUEUED','RUNNING','WAITING_MODEL','WAITING_APPROVAL','EXECUTING_TOOL') AND updated_at < ?",
        arrayOf(ScheduleTime.iso(now - staleAfterMs))
    )

    fun recoverable(): List<Run> = helper.readableDatabase.rawQuery(
        "SELECT id,session_id,message_id,status,checkpoint,error_kind,updated_at FROM agent_run WHERE status='RECOVERABLE' ORDER BY updated_at", null
    ).use { cursor -> buildList { while (cursor.moveToNext()) add(Run(cursor.getString(0), cursor.getString(1), if (cursor.isNull(2)) null else cursor.getLong(2),
                Status.RECOVERABLE, cursor.getString(4), cursor.getString(5), cursor.getString(6))) } }

    fun listForSession(sessionId: String, limit: Int = 100): List<Run> = helper.readableDatabase.rawQuery(
        "SELECT id,session_id,message_id,status,checkpoint,error_kind,updated_at FROM agent_run WHERE session_id=? ORDER BY created_at DESC LIMIT ?",
        arrayOf(sessionId, limit.coerceIn(1, 500).toString()),
    ).use { cursor -> buildList {
        while (cursor.moveToNext()) add(Run(
            cursor.getString(0), cursor.getString(1), if (cursor.isNull(2)) null else cursor.getLong(2),
            runCatching { Status.valueOf(cursor.getString(3)) }.getOrDefault(Status.FAILED),
            if (cursor.isNull(4)) null else cursor.getString(4), if (cursor.isNull(5)) null else cursor.getString(5),
            cursor.getString(6),
        ))
    } }

    fun recoverable(sessionId: String?): Run? {
        val where = if (sessionId == null) "session_id IS NULL" else "session_id = ?"
        val args = if (sessionId == null) emptyArray() else arrayOf(sessionId)
        return helper.readableDatabase.rawQuery(
            "SELECT id,session_id,message_id,status,checkpoint,error_kind,updated_at FROM agent_run WHERE status='RECOVERABLE' AND $where ORDER BY updated_at DESC LIMIT 1",
            args,
        ).use { cursor ->
            if (!cursor.moveToFirst()) null else Run(
                cursor.getString(0), if (cursor.isNull(1)) null else cursor.getString(1),
                if (cursor.isNull(2)) null else cursor.getLong(2), Status.RECOVERABLE,
                if (cursor.isNull(4)) null else cursor.getString(4),
                if (cursor.isNull(5)) null else cursor.getString(5), cursor.getString(6),
            )
        }
    }

    /** A new app process cannot know whether an in-flight external side effect committed. */
    fun markInterrupted(now: Long): Int = helper.writableDatabase.update(
        "agent_run", ContentValues().apply {
            put("status", Status.RECOVERABLE.name)
            put("error_kind", "process_interrupted")
            put("updated_at", ScheduleTime.iso(now))
        },
        "status IN ('QUEUED','RUNNING','WAITING_MODEL','WAITING_APPROVAL','EXECUTING_TOOL')",
        null,
    )

    /** A process-restored approval is never replayed. Pending approvals expire after one day. */
    fun expirePendingApprovals(now: Long, expiryMs: Long = 24L * 60 * 60_000): Int {
        require(expiryMs > 0)
        return helper.writableDatabase.update(
            "agent_run", ContentValues().apply {
                put("status", Status.REVIEWED.name)
                put("error_kind", "approval_expired")
                put("updated_at", ScheduleTime.iso(now))
            },
            "status = 'WAITING_APPROVAL' AND updated_at < ?",
            arrayOf(ScheduleTime.iso(now - expiryMs)),
        )
    }

    /** Marks a user-reviewed interruption so the app will not offer the same recovery again. */
    fun acknowledge(id: String, now: Long): Boolean = helper.writableDatabase.update(
        "agent_run", ContentValues().apply {
            put("status", Status.REVIEWED.name)
            put("updated_at", ScheduleTime.iso(now))
        },
        "id = ? AND status = 'RECOVERABLE'", arrayOf(id),
    ) == 1

    /** Explicitly abandons an uncertain interrupted run and removes its private transcript. */
    fun discardRecoverable(id: String): Boolean {
        val db = helper.writableDatabase
        db.beginTransaction()
        try {
            val deleted = db.delete("agent_run", "id = ? AND status = 'RECOVERABLE'", arrayOf(id)) == 1
            if (deleted) {
                // agent_side_effect predates its own FK and must be removed explicitly.
                db.delete("agent_side_effect", "run_id = ?", arrayOf(id))
                db.delete("agent_transcript", "run_id = ?", arrayOf(id))
            }
            db.setTransactionSuccessful()
            return deleted
        } finally {
            db.endTransaction()
        }
    }

    /** Bounds the local journal and its structured transcript together. */
    fun cleanup(now: Long, retentionDays: Long = 30): Int {
        require(retentionDays >= 0)
        val db = helper.writableDatabase
        val args = arrayOf(ScheduleTime.iso(now - retentionDays * 86_400_000L))
        val terminalRuns = "updated_at < ? AND status IN ('SUCCEEDED','FAILED','CANCELLED','REVIEWED')"
        db.beginTransaction()
        try {
            db.delete("agent_side_effect", "run_id IN (SELECT id FROM agent_run WHERE $terminalRuns)", args)
            db.delete("agent_transcript", "run_id IN (SELECT id FROM agent_run WHERE $terminalRuns)", args)
            val deleted = db.delete("agent_run", terminalRuns, args)
            db.setTransactionSuccessful()
            return deleted
        } finally {
            db.endTransaction()
        }
    }

    /** Returns true only for the first commit of an idempotency key. */
    fun claimSideEffect(runId: String, key: String, now: Long): Boolean = helper.writableDatabase.insertWithOnConflict(
        "agent_side_effect", null, ContentValues().apply {
            put("idempotency_key", "$runId:$key"); put("run_id", runId); put("committed_at", ScheduleTime.iso(now))
        }, SQLiteDatabase.CONFLICT_IGNORE
    ) != -1L
}
