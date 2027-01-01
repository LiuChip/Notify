package com.example.qqaihelper.data

import android.content.ContentValues
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import org.json.JSONObject

/** 草稿行的最小读取形状（字段与 draft 表一一对应，供草稿箱列表使用）。 */
data class DraftEntry(
    val id: Long,
    val source: String,
    val rawContent: String,
    val proposedJson: String,
    val reason: String,
    val status: String,
    val createdAt: String
)

/**
 * 人工确认草稿仓库（draft 表最小真实 CRUD，任务 10）。
 *
 * 任务边界：本仓库只提供持久化原语；「什么该进草稿」（confidence<0.7、
 * target 不存在降级等代码侧判定）是任务 11 DecisionApplier 的职责，
 * 任务 10 的协调器不写草稿（返回 AnalysisResult(decision, emptyList(), null)）。
 *
 * 时间约定同其它仓库：显式 now 参数 → [ScheduleTime.iso] 落库，DB 内不存 epoch。
 */
class DraftRepository(private val helper: SQLiteOpenHelper) {
    fun pendingCount(): Int = android.database.DatabaseUtils.queryNumEntries(
        helper.readableDatabase, "draft", "status = 'pending'"
    ).toInt()


    /** 新建待确认草稿（status 默认 pending），返回 rowId；created_at 取 [now]。 */
    fun insertDraft(
        source: String,
        rawContent: String,
        proposedJson: String,
        reason: String,
        now: Long
    ): Long {
        val values = ContentValues().apply {
            put("source", source)
            put("raw_content", rawContent)
            put("proposed_json", proposedJson)
            put("reason", reason)
            put("created_at", ScheduleTime.iso(now))
        }
        return helper.writableDatabase.insertOrThrow("draft", null, values)
    }

    /** 全部待确认草稿，按插入先后（id 升序）返回。 */
    fun listPending(): List<DraftEntry> =
        helper.readableDatabase.rawQuery(
            "SELECT id, source, raw_content, proposed_json, reason, status, created_at " +
                "FROM draft WHERE status = 'pending' ORDER BY id ASC", null
        ).use { cursor ->
            buildList { while (cursor.moveToNext()) add(mapDraft(cursor)) }
        }

    /** Read a pending draft by id; reviewed/applied entries are never editable again. */
    fun getPending(id: Long): DraftEntry? = helper.readableDatabase.rawQuery(
        "SELECT id, source, raw_content, proposed_json, reason, status, created_at " +
            "FROM draft WHERE id = ? AND status = 'pending'", arrayOf(id.toString())
    ).use { cursor -> if (cursor.moveToFirst()) mapDraft(cursor) else null }

    /** Only local metadata can link proposals to a processing record. The model cannot set it. */
    internal fun linkNotificationDraft(id: Long, group: String, index: Int, count: Int) {
        val json = JSONObject(requireNotNull(getPending(id)).proposedJson)
            .put("notification_group", group)
            .put("candidate_index", index + 1)
            .put("candidate_count", count)
        check(helper.writableDatabase.update("draft", ContentValues().apply {
            put("proposed_json", json.toString())
        }, "id=? AND status='pending'", arrayOf(id.toString())) == 1)
    }

    /** Detect an already analyzed multi-candidate delivery, even after every draft was reviewed. */
    internal fun hasRecentBatch(request: AnalysisRequest, now: Long, excludingProcessingId: String? = null): Boolean {
        // Android rawQuery binds strings only. Distinguish a missing source from an empty one.
        val args = mutableListOf<String>()
        fun matches(value: String?): String {
            if (value == null) return "IS NULL"
            args += value
            return "= ?"
        }
        val query = buildString {
            append("SELECT 1 FROM notification_processing WHERE source_app ${matches(request.sourceApp)}")
            append(" AND source_sender ${matches(request.sourceSender)}")
            append(" AND raw_content=? AND candidate_count>1")
            append(" AND status IN ('WAITING_CONFIRMATION','SUCCEEDED','IGNORED') AND created_at>=?")
            args += request.rawContent
            args += ScheduleTime.iso(now - 86_400_000L)
            excludingProcessingId?.let {
                append(" AND id<>?")
                args += it
            }
            append(" LIMIT 1")
        }
        return helper.readableDatabase.rawQuery(query, args.toTypedArray()).use { it.moveToFirst() }
    }

    /** Creates the item and consumes the pending draft in one transaction. */
    internal fun applyPending(id: Long, now: Long = System.currentTimeMillis(), createItem: () -> Long): Long? {
        val db = helper.writableDatabase
        return db.inTransaction {
            val entry = getPending(id) ?: return@inTransaction null
            val updated = db.update(
                "draft", ContentValues().apply { put("status", "applied") },
                "id = ? AND status = 'pending'", arrayOf(id.toString())
            )
            if (updated == 1) createItem().also { updateGroup(db, entry, it, now) } else null
        }
    }

    internal fun rejectPending(id: Long, now: Long = System.currentTimeMillis()) {
        val db = helper.writableDatabase
        db.inTransaction {
            val entry = getPending(id) ?: return@inTransaction
            if (db.update(
                "draft", ContentValues().apply { put("status", "rejected") },
                "id = ? AND status = 'pending'", arrayOf(id.toString())
            ) == 1) updateGroup(db, entry, null, now)
        }
    }

    private fun updateGroup(db: SQLiteDatabase, entry: DraftEntry, itemId: Long?, now: Long) {
        if (entry.source != InputSource.NOTIFICATION.name) return
        val group = runCatching { JSONObject(entry.proposedJson).getString("notification_group") }.getOrNull()
            ?: return
        val store = NotificationProcessingStore(helper)
        val processing = store.get(group) ?: return // Retention may have expired while a proposal was pending.
        if (processing.request.rawContent != entry.rawContent) return
        val next = db.rawQuery(
            "SELECT id, proposed_json FROM draft WHERE source='NOTIFICATION' AND status='pending' " +
                "AND raw_content=? ORDER BY id", arrayOf(entry.rawContent)
        ).use { cursor ->
            while (cursor.moveToNext()) {
                if (runCatching { JSONObject(cursor.getString(1)).optString("notification_group") }
                        .getOrNull() == group) return@use cursor.getLong(0)
            }
            null
        }
        val items = (processing.itemIds + listOfNotNull(itemId)).distinct()
        store.reviewCandidate(db, group, items, next, now)
    }

    fun updateStatus(id: Long, status: String) {
        val updated = helper.writableDatabase.update(
            "draft",
            ContentValues().apply { put("status", status) },
            "id = ?",
            arrayOf(id.toString())
        )
        check(updated == 1) { "Draft $id not found for updateStatus" }
    }

    /** 删除草稿；id 不存在则抛异常。 */
    fun delete(id: Long) {
        val deleted = helper.writableDatabase.delete(
            "draft", "id = ?", arrayOf(id.toString())
        )
        check(deleted == 1) { "Draft $id not found for delete" }
    }

    private fun mapDraft(cursor: Cursor): DraftEntry = DraftEntry(
        id = cursor.getLong(cursor.getColumnIndexOrThrow("id")),
        source = cursor.getString(cursor.getColumnIndexOrThrow("source")),
        rawContent = cursor.getString(cursor.getColumnIndexOrThrow("raw_content")),
        proposedJson = cursor.getString(cursor.getColumnIndexOrThrow("proposed_json")),
        reason = cursor.getString(cursor.getColumnIndexOrThrow("reason")),
        status = cursor.getString(cursor.getColumnIndexOrThrow("status")),
        createdAt = cursor.getString(cursor.getColumnIndexOrThrow("created_at"))
    )
}
