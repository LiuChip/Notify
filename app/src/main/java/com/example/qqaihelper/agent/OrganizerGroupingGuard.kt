package com.example.qqaihelper.agent

import android.database.sqlite.SQLiteDatabase
import com.example.qqaihelper.data.EventArchiveRefresher

/** Group membership also carries calendar intervals and the parent/child task hierarchy. */
internal class OrganizerGroupingGuard(
    private val db: SQLiteDatabase,
    private val splitDestinations: (Long) -> Map<Long, Long>,
) {
    fun allows(op: ChangeOperation): Boolean = when (op) {
        is ChangeOperation.Attach -> {
            val target = op.eventRef?.value?.toLongOrNull()
            val unchanged = (op.eventRef == null || target != null) && db.rawQuery(
                "SELECT event_id FROM item WHERE id=?", arrayOf(op.itemId.toString())
            ).use { it.moveToFirst() && it.getString(0) == target?.toString() }
            unchanged || (acceptsItems(target) && independentItem(op.itemId, target))
        }
        is ChangeOperation.CreateItem -> acceptsItems(op.eventRef?.value?.toLongOrNull())
        is ChangeOperation.MergeItem -> op.sourceIds.all { independentItem(it, null) }
        is ChangeOperation.MergeEvent -> op.sourceIds.all { ordinaryGroup(it, merging = true) }
        is ChangeOperation.SplitEvent -> ordinaryGroup(op.eventId, merging = false) && preservesFamilies(op.eventId)
        else -> true
    }

    // An automatically archived group can reopen when an active task moves into it.
    private fun acceptsItems(target: Long?): Boolean {
        if (target == null) return true
        return db.rawQuery(
            """SELECT 1 FROM event e WHERE e.id=? AND
               (e.status != 'archived' OR ${EventArchiveRefresher.notManuallyArchived("e.id")})""",
            arrayOf(target.toString())
        ).use { it.moveToFirst() }
    }

    // IcalendarExchange resolves a duration by matching an item deadline to the event's
    // start/end. Neither losing its existing interval nor acquiring a different one is safe.
    private fun independentItem(itemId: Long, target: Long?): Boolean = db.rawQuery(
        """SELECT 1 FROM item i
           WHERE i.id=? AND i.parent_id IS NULL
             AND NOT EXISTS (SELECT 1 FROM item child WHERE child.parent_id=i.id)
             AND NOT EXISTS (
               SELECT 1 FROM event e WHERE (e.id=i.event_id OR e.id=?)
                 AND e.start_at < e.end_at
                 AND (e.start_at IN (i.due, i.due_at) OR e.end_at IN (i.due, i.due_at))
             )""",
        arrayOf(itemId.toString(), target?.toString().orEmpty())
    ).use { it.moveToFirst() }

    private fun ordinaryGroup(eventId: Long, merging: Boolean): Boolean = db.rawQuery(
        "SELECT status FROM event WHERE id=? AND start_at IS NULL AND end_at IS NULL", arrayOf(eventId.toString())
    ).use { it.moveToFirst() && (!merging || it.getString(0) != "archived") }

    // Parent links may have been added after a previous merge. A split cannot strand
    // the child in a different original group.
    private fun preservesFamilies(eventId: Long): Boolean {
        val destinations = splitDestinations(eventId)
        if (!destinations.values.toSet().all(::acceptsItems)) return false
        return db.rawQuery(
            "SELECT id, parent_id FROM item WHERE event_id=? AND parent_id IS NOT NULL",
            arrayOf(eventId.toString())
        ).use { rows ->
            while (rows.moveToNext()) {
                val destination = destinations[rows.getLong(0)] ?: return false
                if (destination != destinations[rows.getLong(1)]) return false
            }
            true
        }
    }
}
