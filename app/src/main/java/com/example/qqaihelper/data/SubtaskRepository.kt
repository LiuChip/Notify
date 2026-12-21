package com.example.qqaihelper.data

import android.database.sqlite.SQLiteOpenHelper
import com.example.qqaihelper.reminder.ReminderStore

/** Explicit parent/child task relationships. Proposals are kept outside item until confirmed. */
class SubtaskRepository(private val helper: SQLiteOpenHelper) {
    data class NewChild(val title: String, val deadlineMillis: Long?, val reminders: List<ReminderStore.Spec>)



    private val items = ItemRepository(helper)

    /** Eligible parent tasks, ordered in the same way as the visible schedule. */
    fun listParents(): List<Item> = helper.readableDatabase.rawQuery(
        """SELECT i.* FROM item i LEFT JOIN event e ON e.id=i.event_id
           WHERE i.type='task' AND i.parent_id IS NULL AND i.done=0 AND i.deleted_at IS NULL
             AND i.merged_into IS NULL AND (e.status IS NULL OR e.status!='archived')
           ORDER BY COALESCE(i.due_at,i.due),i.id""", null
    ).use { cursor -> buildList { while (cursor.moveToNext()) add(items.mapItem(cursor)) } }

    fun list(parentId: Long): List<Item> = list(helper.readableDatabase, parentId)

    private fun list(db: android.database.sqlite.SQLiteDatabase, parentId: Long): List<Item> = db.rawQuery(
        "SELECT * FROM item WHERE parent_id=? AND deleted_at IS NULL AND merged_into IS NULL ORDER BY sort_order,id",
        arrayOf(parentId.toString())
    ).use { cursor ->
        buildList { while (cursor.moveToNext()) add(items.mapItem(cursor)) }
    }

    private fun get(db: android.database.sqlite.SQLiteDatabase, id: Long): Item? = db.rawQuery(
        "SELECT * FROM item WHERE id=?", arrayOf(id.toString())
    ).use { cursor -> if (cursor.moveToFirst()) items.mapItem(cursor) else null }

    fun progress(parentId: Long): Pair<Int, Int> = helper.readableDatabase.rawQuery(
        "SELECT COUNT(*), COALESCE(SUM(CASE WHEN done=1 THEN 1 ELSE 0 END),0) " +
            "FROM item WHERE parent_id=? AND deleted_at IS NULL AND merged_into IS NULL",
        arrayOf(parentId.toString())
    ).use { it.moveToFirst(); it.getInt(0) to it.getInt(1) }

    /**
     * Writes an edited AI proposal atomically after the user confirms it. Every child gets only
     * its explicitly selected deadline/reminders. ItemRepository enforces required reminders
     * when a no-deadline task is inserted.
     */
    fun createChildren(parentId: Long, drafts: List<NewChild>, now: Long): List<Long>? {
        require(drafts.size in 1..20)
        drafts.forEach {
            require(it.title.trim().length in 1..80 && it.title.none(Char::isISOControl))
            require(it.reminders.size <= 8)
        }
        val db = helper.writableDatabase
        return db.inTransaction {
            val parent = get(db, parentId) ?: return@inTransaction null
            if (parent.type != ItemType.TASK || parent.parentId != null || parent.done ||
                parent.deletedAt != null || parent.mergedInto != null) return@inTransaction null
            val firstOrder = list(db, parentId).size
            val createdAt = ScheduleTime.iso(now)
            drafts.mapIndexed { offset, child ->
                require(child.deadlineMillis == null || child.deadlineMillis > now) {
                    "Subtask deadlines must be in the future"
                }
                val deadline = child.deadlineMillis?.let(ScheduleTime::iso)
                items.create(
                    Item(
                        id = 0, eventId = parent.eventId, type = ItemType.TASK, title = child.title.trim(),
                        due = deadline ?: createdAt, dueInferred = false, dueRaw = null,
                        nextOccurrence = null, rrule = null, done = false, content = null, sourceItems = null,
                        mergedInto = null, deletedAt = null, sourceApp = null, sourceSender = null,
                        importance = null, aiCreated = false, createdAt = createdAt, updatedAt = createdAt,
                        dueAt = deadline, parentId = parentId, sortOrder = firstOrder + offset,
                    ),
                    now,
                    child.reminders,
                )
            }
        }
    }

    /** Attaches a root-level task at an insertion index and shifts existing siblings atomically. */
    fun attach(itemId: Long, parentId: Long, order: Int, now: Long): Boolean {
        require(order >= 0)
        val db = helper.writableDatabase
        return db.inTransaction {
            val parent = get(db, parentId) ?: return@inTransaction false
            val child = get(db, itemId) ?: return@inTransaction false
            if (itemId == parentId || parent.type != ItemType.TASK || parent.parentId != null ||
                parent.deletedAt != null || parent.mergedInto != null || parent.done ||
                child.type != ItemType.TASK || child.parentId != null || child.deletedAt != null || child.mergedInto != null ||
                child.eventId != parent.eventId) return@inTransaction false

            val siblings = list(db, parentId)
            if (order > siblings.size) return@inTransaction false
            val orderedIds = siblings.map { it.id }.toMutableList().apply { add(order, itemId) }
            orderedIds.forEachIndexed { index, id ->
                val targetParentId = parentId
                if (items.updateSubtaskStructure(id, targetParentId, index, now) == null) {
                    error("Subtask $id became unavailable while attaching")
                }
            }
            true
        }
    }

    /** Persists a complete child ordering. Partial, duplicate, and foreign IDs are rejected. */
    fun reorder(parentId: Long, orderedIds: List<Long>, now: Long): Boolean {
        if (orderedIds.distinct().size != orderedIds.size) return false
        val db = helper.writableDatabase
        return db.inTransaction {
            val expected = list(db, parentId).map { it.id }
            if (orderedIds.size != expected.size || orderedIds.toSet() != expected.toSet()) return@inTransaction false
            orderedIds.forEachIndexed { index, id ->
                if (items.updateSubtaskStructure(id, parentId, index, now) == null) {
                    error("Subtask $id became unavailable while reordering")
                }
            }
            true
        }
    }

    /** Soft-deletes one child so the existing recycle-bin restore path keeps the parent link. */
    fun delete(parentId: Long, itemId: Long, now: Long): Boolean {
        val db = helper.writableDatabase
        return db.inTransaction {
            val child = get(db, itemId) ?: return@inTransaction false
            if (child.parentId != parentId || child.deletedAt != null || child.mergedInto != null) {
                return@inTransaction false
            }
            items.softDelete(itemId, now)
            true
        }
    }
}
