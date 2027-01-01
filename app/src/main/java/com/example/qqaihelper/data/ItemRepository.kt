package com.example.qqaihelper.data

import android.content.ContentValues
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.icu.lang.UCharacter
import com.example.qqaihelper.reminder.ReminderStore
import org.json.JSONObject

/**
 * 条目仓库：唯一有效集定义的持有者。
 *
 * 铁律：
 * - [EffectiveSql] 是全项目唯一的有效判定 SQL，Kotlin/Python 共用同一语义；
 * - 调用方传 epoch milliseconds，仓库在边界转换为规范化 ISO-8601 UTC 文本
 *   后参数绑定；
 * - 不做时间窗、不做 top-N、不做相似度筛选——有效集必须全量返回。
 *
 * 所有会改变条目有效性的写入（create/update/setDone/softDelete）都在同一
 * 事务内刷新所属 event 的归档状态。
 */
class ItemRepository(private val helper: SQLiteOpenHelper) {

    companion object {
        /**
         * 有效性谓词（不含 event_status 子句）——全项目唯一的“条目是否有效”定义。
         * [EffectiveSql] 与 [EventArchiveRefresher] 都从这里构建，避免谓词漂移。
         * `?` 绑定 epoch `now` 转换后的规范化 ISO-8601 UTC 字符串。
         */
        internal const val OpenWhere = "deleted_at IS NULL AND merged_into IS NULL AND done = 0"
        private const val EffectiveDue = "COALESCE(next_occurrence, due_at, due)"
        internal const val ValidityWhere =
            "$OpenWhere AND (type = 'task' OR $EffectiveDue >= ?)"

        /**
         * 唯一有效集 SQL。
         * 在 [ValidityWhere] 之上追加事件未归档子句（规则⑤），并按
         * 下一次发生时间、截止时间、兼容旧数据的时间依次取值，再按 id 排序。`:now` 以 `?` 绑定。
         */
        const val EffectiveSql: String =
            "SELECT * FROM v_joined_item WHERE " + ValidityWhere +
                " AND (event_status IS NULL OR event_status != 'archived')" +
                " ORDER BY $EffectiveDue, id"
    }

    /** 逾期待办保留到完成或移除。已结束的日程和备忘只在历史查询中返回。 */
    fun queryEffective(now: Long): List<Item> {
        val nowIso = ScheduleTime.iso(now)
        return helper.readableDatabase.rawQuery(EffectiveSql, arrayOf(nowIso)).use { cursor ->
            buildList {
                while (cursor.moveToNext()) add(mapItem(cursor))
            }
        }
    }

    /** Lists non-deleted, unmerged items, including completed and historical rows. */
    internal fun listVisible(eventId: Long?, ungrouped: Boolean, type: ItemType?, done: Boolean?): List<Item> {
        val conditions = mutableListOf("deleted_at IS NULL", "merged_into IS NULL")
        val args = mutableListOf<String>()
        if (ungrouped) {
            conditions += "event_id IS NULL"
        } else if (eventId != null) {
            conditions += "event_id = ?"
            args += eventId.toString()
        }
        if (type != null) {
            conditions += "type = ?"
            args += type.name.lowercase()
        }
        if (done != null) {
            conditions += "done = ?"
            args += if (done) "1" else "0"
        }
        val sql = "SELECT * FROM item WHERE ${conditions.joinToString(" AND ")} ORDER BY $EffectiveDue, id"
        return helper.readableDatabase.rawQuery(sql, args.toTypedArray()).use { cursor ->
            buildList { while (cursor.moveToNext()) add(mapItem(cursor)) }
        }
    }

    /** Search visible history by text and optional half-open range; a dated event can overlap the range before its deadline. */
    fun search(text: String, from: Long? = null, until: Long? = null): List<Item> {
        if (from != null && until != null && from >= until) return emptyList()
        val conditions = mutableListOf("deleted_at IS NULL", "merged_into IS NULL")
        val args = mutableListOf<String>()
        val query = UCharacter.foldCase(text.trim(), true)
        fun matches(value: String?): Boolean =
            value != null && UCharacter.foldCase(value, true).contains(query)
        if (from != null) {
            conditions += "$EffectiveDue >= ?"
            args += ScheduleTime.iso(from)
        }
        if (until != null) {
            // Only non-repeating windows use the original start date for overlap.
            conditions += "COALESCE(next_occurrence, " +
                "(SELECT start_at FROM event WHERE id = item.event_id AND end_at = COALESCE(item.due_at, item.due)), " +
                "due_at, due) < ?"
            args += ScheduleTime.iso(until)
        }
        val sql = "SELECT * FROM item WHERE ${conditions.joinToString(" AND ")} ORDER BY $EffectiveDue, id"
        return helper.readableDatabase.rawQuery(sql, args.toTypedArray()).use { cursor ->
            // SQLite LIKE only folds ASCII; scan all date/visibility candidates in order.
            val fields = listOf("title", "content", "source_app", "source_sender")
                .map(cursor::getColumnIndexOrThrow)
            buildList {
                while (cursor.moveToNext()) {
                    if (query.isEmpty() || fields.any { matches(cursor.getString(it)) }) {
                        add(mapItem(cursor))
                    }
                }
            }
        }
    }

    /** 按 id 读取单条（含软删/已合并行——物理行永不消失）；不存在返回 null。 */
    fun get(id: Long): Item? = load(helper.readableDatabase, id)

    /** Most recent source and change records for an item's detail screen. */
    fun changeHistory(id: Long, limit: Int = 50): List<ItemChangeHistory> {
        require(limit in 1..200)
        return helper.readableDatabase.rawQuery(
            "SELECT id,item_id,action,before_json,after_json,source,actor,created_at " +
                "FROM item_change_history WHERE item_id=? ORDER BY id DESC LIMIT ?",
            arrayOf(id.toString(), limit.toString()),
        ).use { cursor ->
            buildList {
                while (cursor.moveToNext()) add(
                    ItemChangeHistory(
                        id = cursor.getLong(0),
                        itemId = cursor.getLong(1),
                        action = cursor.getString(2),
                        beforeJson = nullableString(cursor, "before_json"),
                        afterJson = nullableString(cursor, "after_json"),
                        source = nullableString(cursor, "source"),
                        actor = nullableString(cursor, "actor"),
                        createdAt = cursor.getString(7),
                    )
                )
            }
        }
    }

    /** 新建条目；返回 rowId。若挂有 event，同事务刷新其归档状态。 */
    fun create(item: Item, now: Long, reminders: List<ReminderStore.Spec> = emptyList()): Long {
        val db = helper.writableDatabase
        return db.inTransaction {
            val values = toValues(item)
            if (item.id != 0L) values.put("id", item.id)
            val id = db.insertOrThrow("item", null, values)
            EventArchiveRefresher.refresh(db, item.eventId, now)
            ReminderStore.record(db, item.copy(id = id), now)
            insertReminders(db, id, reminders)
            requireUndatedTaskReminder(db, item.copy(id = id))
            recordHistory(db, item.copy(id = id), "created", null, item, now)
            id
        }
    }

    /** 全列更新（created_at 除外，防止调用方误改历史）；同事务刷新旧/新所属 event 的归档状态。 */
    fun update(item: Item, now: Long, reminders: List<ReminderStore.Spec> = emptyList()) {
        val db = helper.writableDatabase
        db.inTransaction {
            val before = load(db, item.id)
            val previousEventId = before?.eventId
            val values = toValues(item)
            values.remove("created_at")
            val updated = db.update("item", values, "id = ?", arrayOf(item.id.toString()))
            check(updated == 1) { "Item ${item.id} not found for update" }
            EventArchiveRefresher.refresh(db, previousEventId, now)
            EventArchiveRefresher.refresh(db, item.eventId, now)
            ReminderStore.record(db, item, now)
            insertReminders(db, item.id, reminders)
            requireUndatedTaskReminder(db, item)
            if (before != null && before != item) recordHistory(db, item, "updated", before, item, now)
        }
    }

    /** Updates only a task's hierarchy/order fields without changing its reminder semantics. */
    internal fun updateSubtaskStructure(id: Long, parentId: Long?, sortOrder: Int, now: Long): Item? {
        require(sortOrder >= 0)
        val db = helper.writableDatabase
        return db.inTransaction {
            val before = load(db, id) ?: return@inTransaction null
            if (before.type != ItemType.TASK || before.deletedAt != null || before.mergedInto != null) {
                return@inTransaction null
            }
            val after = before.copy(parentId = parentId, sortOrder = sortOrder, updatedAt = ScheduleTime.iso(now))
            if (before == after) return@inTransaction before
            val values = toValues(after).apply { remove("created_at") }
            check(db.update("item", values, "id = ?", arrayOf(id.toString())) == 1) {
                "Item $id not found for hierarchy update"
            }
            recordHistory(db, after, "updated", before, after, now)
            after
        }
    }

    /** Applies a validated notification change and its audit snapshot in one DB transaction. */
    internal fun applyNotificationChange(
        id: Long,
        kind: NotificationChangeKind,
        sourceApp: String?,
        sourceSender: String?,
        now: Long,
        reminders: List<ReminderStore.Spec> = emptyList(),
        resetReminders: Boolean = false,
        reviewed: Boolean = false,
        edit: (Item) -> Item,
    ): Item? {
        require(kind != NotificationChangeKind.ADD)
        val db = helper.writableDatabase
        return db.inTransaction {
            val before = load(db, id) ?: return@inTransaction null
            if (before.deletedAt != null || before.mergedInto != null || before.done) return@inTransaction null
            val proposed = edit(before)
            require(proposed.id == before.id) { "Notification change cannot replace an item's identity" }
            if (proposed == before) return@inTransaction before
            val after = proposed.copy(updatedAt = ScheduleTime.iso(now), aiCreated = !reviewed && before.aiCreated)

            val values = toValues(after).apply { remove("created_at") }
            check(db.update("item", values, "id = ?", arrayOf(id.toString())) == 1) {
                "Item $id disappeared while applying notification change"
            }
            EventArchiveRefresher.refresh(db, before.eventId, now)
            EventArchiveRefresher.refresh(db, after.eventId, now)

            if (kind == NotificationChangeKind.CANCEL || after.deletedAt != null || after.type == ItemType.MEMO) {
                // Keep canceled rows so the post-commit scheduler can cancel their exact PendingIntents.
                ReminderStore.cancelForItem(db, id)
            } else {
                if (resetReminders) ReminderStore.cancelForItem(db, id)
                ReminderStore.record(db, after, now)
                insertReminders(db, id, reminders)
                requireUndatedTaskReminder(db, after)
            }
            recordHistory(
                db = db,
                item = after,
                action = "notification_${kind.name.lowercase()}",
                before = before,
                after = after,
                now = now,
                source = sourceApp,
                actor = if (reviewed) "user" else "notification",
                changeSourceSender = sourceSender,
            )
            after
        }
    }

    /** Applies an editor's changes to the latest available row in a single transaction. */
    internal fun editAvailable(
        id: Long,
        now: Long,
        reminders: List<ReminderStore.Spec> = emptyList(),
        edit: (Item) -> Item,
    ): List<Long>? {
        val db = helper.writableDatabase
        return db.inTransaction {
            val current = load(db, id)
            if (current == null || current.deletedAt != null || current.mergedInto != null) {
                return@inTransaction null
            }
            val edited = edit(current)
            if (edited != current) {
                update(edited.copy(aiCreated = false, updatedAt = ScheduleTime.iso(now)), now, reminders)
            } else if (reminders.isNotEmpty()) {
                insertReminders(db, id, reminders)
            }
            requireUndatedTaskReminder(db, edited)
            listOfNotNull(current.eventId, edited.eventId).distinct()
        }
    }

    /** 完成/取消完成；同事务刷新所属 event 归档状态。 */
    fun setDone(id: Long, done: Boolean, now: Long) {
        val db = helper.writableDatabase
        db.inTransaction {
            val eventId = eventIdOf(db, id)
            val before = load(db, id)
            val values = ContentValues().apply {
                put("done", if (done) 1 else 0)
                put("updated_at", ScheduleTime.iso(now))
            }
            val updated = db.update("item", values, "id = ?", arrayOf(id.toString()))
            check(updated == 1) { "Item $id not found for setDone" }
            EventArchiveRefresher.refresh(db, eventId, now)
            db.rawQuery("SELECT * FROM item WHERE id = ?", arrayOf(id.toString())).use {
                if (it.moveToFirst()) {
                    val after = mapItem(it)
                    ReminderStore.record(db, after, now)
                    before?.let { old -> recordHistory(db, after, if (done) "completed" else "reopened", old, after, now) }
                }
            }
        }
    }

    /** 软删除（置 deleted_at，物理行保留，审计与回滚依赖它）。 */
    fun softDelete(id: Long, now: Long) {
        check(deleteAvailable(id, now)) { "Item $id unavailable for softDelete" }
    }

    /** Check availability and the confirmed title under the same lock as the history write. */
    internal fun deleteAvailable(id: Long, now: Long, expectedTitle: String? = null): Boolean {
        val db = helper.writableDatabase
        return db.inTransaction {
            val before = load(db, id) ?: return@inTransaction false
            if (before.deletedAt != null || before.mergedInto != null ||
                (expectedTitle != null && expectedTitle != before.title)
            ) return@inTransaction false
            val isoNow = ScheduleTime.iso(now)
            val values = ContentValues().apply {
                put("deleted_at", isoNow)
                put("updated_at", isoNow)
            }
            check(db.update("item", values, "id = ?", arrayOf(id.toString())) == 1)
            EventArchiveRefresher.refresh(db, before.eventId, now)
            val after = checkNotNull(load(db, id))
            ReminderStore.record(db, after, now)
            recordHistory(db, after, "deleted", before, after, now)
            true
        }
    }

    /** Lists soft-deleted rows for the recycle bin without exposing them to normal queries. */
    fun listDeleted(): List<Item> = helper.readableDatabase.rawQuery(
        "SELECT * FROM item WHERE deleted_at IS NOT NULL AND merged_into IS NULL ORDER BY deleted_at DESC, id DESC", null
    ).use { cursor -> buildList { while (cursor.moveToNext()) add(mapItem(cursor)) } }

    /** Restores a row and rebuilds its event/reminder state in one transaction. */
    fun restore(id: Long, now: Long): Boolean {
        val db = helper.writableDatabase
        return db.inTransaction {
            val item = load(db, id) ?: return@inTransaction false
            val updated = db.update("item", ContentValues().apply {
                putNull("deleted_at")
                put("updated_at", ScheduleTime.iso(now))
            }, "id = ? AND deleted_at IS NOT NULL", arrayOf(id.toString()))
            if (updated != 1) return@inTransaction false
            EventArchiveRefresher.refresh(db, item.eventId, now)
            ReminderStore.record(db, id, now)
            load(db, id)?.let { recordHistory(db, it, "restored", item, it, now) }
            true
        }
    }

    /** Permanently removes one already-deleted row. Normal rows cannot be purged accidentally. */
    fun purge(id: Long): Boolean = helper.writableDatabase.delete(
        "item", "id = ? AND deleted_at IS NOT NULL", arrayOf(id.toString())
    ) == 1

    fun purgeDeletedBefore(cutoff: Long): Int = helper.writableDatabase.delete(
        "item", "deleted_at IS NOT NULL AND deleted_at < ?", arrayOf(ScheduleTime.iso(cutoff))
    )

    // ==================== internal ====================

    private fun load(db: SQLiteDatabase, id: Long): Item? =
        db.rawQuery("SELECT * FROM item WHERE id = ?", arrayOf(id.toString())).use { cursor ->
            if (cursor.moveToFirst()) mapItem(cursor) else null
        }

    private fun eventIdOf(db: SQLiteDatabase, id: Long): Long? =
        db.rawQuery("SELECT event_id FROM item WHERE id = ?", arrayOf(id.toString())).use { cursor ->
            if (cursor.moveToFirst()) nullableLong(cursor, "event_id") else null
        }

    private fun insertReminders(db: SQLiteDatabase, itemId: Long, reminders: List<ReminderStore.Spec>) {
        reminders.forEach { spec ->
            var requestCode = (System.nanoTime() xor itemId xor spec.triggerAt.hashCode().toLong()).toInt()
            while (db.rawQuery("SELECT 1 FROM reminder WHERE request_code=?", arrayOf(requestCode.toString())).use { it.moveToFirst() }) {
                requestCode++
            }
            ReminderStore.create(db, itemId, spec, requestCode)
        }
    }

    private fun requireUndatedTaskReminder(db: SQLiteDatabase, item: Item) {
        if (item.type != ItemType.TASK || item.dueAt != null || item.done || item.deletedAt != null || item.mergedInto != null) return
        val hasReminder = db.rawQuery(
            "SELECT 1 FROM reminder WHERE item_id=? AND explicit=1 AND status='scheduled' LIMIT 1",
            arrayOf(item.id.toString()),
        ).use { it.moveToFirst() }
        require(hasReminder) { "Tasks without a deadline require a user-configured reminder" }
    }

    private fun toValues(item: Item): ContentValues = ContentValues().apply {
        if (item.eventId != null) put("event_id", item.eventId) else putNull("event_id")
        put("type", item.type.name.lowercase())
        put("title", item.title)
        // Keep the old NOT NULL anchor for database and Python compatibility. A row
        // whose domain deadline is null uses creation time only as an internal anchor.
        put("due", item.due.ifBlank { item.createdAt })
        put("due_at", item.dueAt)
        put("due_inferred", if (item.dueInferred) 1 else 0)
        put("due_raw", item.dueRaw)
        put("next_occurrence", item.nextOccurrence)
        put("rrule", item.rrule)
        put("done", if (item.done) 1 else 0)
        put("content", item.content)
        put("source_items", item.sourceItems)
        if (item.mergedInto != null) put("merged_into", item.mergedInto) else putNull("merged_into")
        if (item.parentId != null) put("parent_id", item.parentId) else putNull("parent_id")
        put("sort_order", item.sortOrder)
        put("deleted_at", item.deletedAt)
        put("source_app", item.sourceApp)
        put("source_sender", item.sourceSender)
        put("importance", item.importance)
        put("ai_created", if (item.aiCreated) 1 else 0)
        put("created_at", item.createdAt)
        put("updated_at", item.updatedAt)
    }

    internal fun mapItem(cursor: Cursor): Item = Item(
        id = cursor.getLong(cursor.getColumnIndexOrThrow("id")),
        eventId = nullableLong(cursor, "event_id"),
        type = ItemType.valueOf(
            cursor.getString(cursor.getColumnIndexOrThrow("type")).uppercase()
        ),
        title = cursor.getString(cursor.getColumnIndexOrThrow("title")),
        due = cursor.getString(cursor.getColumnIndexOrThrow("due")),
        dueInferred = cursor.getInt(cursor.getColumnIndexOrThrow("due_inferred")) == 1,
        dueRaw = nullableString(cursor, "due_raw"),
        nextOccurrence = nullableString(cursor, "next_occurrence"),
        rrule = nullableString(cursor, "rrule"),
        done = cursor.getInt(cursor.getColumnIndexOrThrow("done")) == 1,
        content = nullableString(cursor, "content"),
        sourceItems = nullableString(cursor, "source_items"),
        mergedInto = nullableLong(cursor, "merged_into"),
        deletedAt = nullableString(cursor, "deleted_at"),
        sourceApp = nullableString(cursor, "source_app"),
        sourceSender = nullableString(cursor, "source_sender"),
        importance = nullableString(cursor, "importance"),
        aiCreated = cursor.getInt(cursor.getColumnIndexOrThrow("ai_created")) == 1,
        createdAt = cursor.getString(cursor.getColumnIndexOrThrow("created_at")),
        updatedAt = nullableString(cursor, "updated_at"),
        dueAt = nullableString(cursor, "due_at"),
        parentId = nullableLong(cursor, "parent_id"),
        sortOrder = cursor.getInt(cursor.getColumnIndexOrThrow("sort_order"))
    )

    internal fun recordHistory(
        db: SQLiteDatabase,
        item: Item,
        action: String,
        before: Item?,
        after: Item,
        now: Long,
        source: String? = item.sourceApp,
        actor: String = if (item.aiCreated) "ai" else "user",
        changeSourceSender: String? = null,
    ) {
        fun snapshot(value: Item?, includeChangeSource: Boolean = false) = value?.let {
            JSONObject().apply {
                put("title", it.title)
                put("type", it.type.name)
                put("dueAt", it.dueAt ?: JSONObject.NULL)
                put("eventId", it.eventId ?: JSONObject.NULL)
                put("done", it.done)
                put("parentId", it.parentId ?: JSONObject.NULL)
                put("content", it.content ?: JSONObject.NULL)
                put("deletedAt", it.deletedAt ?: JSONObject.NULL)
                put("sourceApp", it.sourceApp ?: JSONObject.NULL)
                put("sourceSender", it.sourceSender ?: JSONObject.NULL)
                if (includeChangeSource) {
                    put("changeSourceApp", source ?: JSONObject.NULL)
                    put("changeSourceSender", changeSourceSender ?: JSONObject.NULL)
                }
            }.toString()
        }
        db.execSQL(
            "INSERT INTO item_change_history(item_id,action,before_json,after_json,source,actor,created_at) VALUES(?,?,?,?,?,?,?)",
            arrayOf(item.id, action, snapshot(before), snapshot(after, includeChangeSource = true), source, actor, ScheduleTime.iso(now))
        )
    }

    private fun nullableString(cursor: Cursor, column: String): String? {
        val index = cursor.getColumnIndexOrThrow(column)
        return if (cursor.isNull(index)) null else cursor.getString(index)
    }

    private fun nullableLong(cursor: Cursor, column: String): Long? {
        val index = cursor.getColumnIndexOrThrow(column)
        return if (cursor.isNull(index)) null else cursor.getLong(index)
    }
}
