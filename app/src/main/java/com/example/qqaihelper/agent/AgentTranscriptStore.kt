package com.example.qqaihelper.agent

import android.content.ContentValues
import android.database.sqlite.SQLiteOpenHelper
import com.example.qqaihelper.data.ScheduleTime
import org.json.JSONObject

/** Durable, redacted timeline for an Agent run. Full private reasoning is never stored. */
class AgentTranscriptStore(private val helper: SQLiteOpenHelper) {
    data class Event(val id: Long, val runId: String, val sequence: Int, val kind: Kind, val summary: String, val payload: String?, val createdAt: String)
    enum class Kind { USER_MESSAGE, ASSISTANT_MESSAGE, REASONING_SUMMARY, TOOL_CALL, TOOL_RESULT, FILE_ACTIVITY, APPROVAL_REQUEST, ERROR, RUN_COMPLETED }

    fun append(runId: String, sequence: Int, kind: Kind, summary: String, payload: JSONObject? = null, now: Long): Long {
        require(summary.length <= 4096)
        val safePayload = payload?.toString()?.takeIf { it.toByteArray().size <= 16 * 1024 }
        return helper.writableDatabase.insertOrThrow("agent_transcript", null, ContentValues().apply {
            put("run_id", runId); put("sequence", sequence); put("kind", kind.name)
            put("summary", summary); put("payload_json", safePayload); put("created_at", ScheduleTime.iso(now))
        })
    }

    fun list(runId: String, limit: Int = 500): List<Event> = helper.readableDatabase.rawQuery(
        "SELECT id,run_id,sequence,kind,summary,payload_json,created_at FROM agent_transcript WHERE run_id=? ORDER BY sequence,id LIMIT ?",
        arrayOf(runId, limit.coerceIn(1, 2000).toString())
    ).use { cursor -> buildList {
        while (cursor.moveToNext()) add(Event(cursor.getLong(0), cursor.getString(1), cursor.getInt(2), Kind.valueOf(cursor.getString(3)), cursor.getString(4), if (cursor.isNull(5)) null else cursor.getString(5), cursor.getString(6)))
    } }
}
