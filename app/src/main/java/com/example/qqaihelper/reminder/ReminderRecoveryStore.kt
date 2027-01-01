package com.example.qqaihelper.reminder

import android.database.sqlite.SQLiteDatabase
import com.example.qqaihelper.AppLogger
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/** Live-only outbox. It has no item FK: deleted items can still have an alarm to cancel. */
internal object ReminderRecoveryStore {
    private val drainLock = Any()
    private val revision = MutableStateFlow(0L)
    val changes = revision.asStateFlow()

    fun notifyChanged() = revision.update { it + 1 }

    data class PendingItem(val id: Long, val title: String?)

    fun pendingItems(db: SQLiteDatabase): List<PendingItem> {
        if (!tableExists(db)) return emptyList()
        return db.rawQuery(
            """SELECT r.item_id, i.title FROM reminder_recovery r
                LEFT JOIN item i ON i.id=r.item_id AND i.deleted_at IS NULL AND i.merged_into IS NULL
                ORDER BY r.item_id""", null
        ).use { cursor ->
            buildList { while (cursor.moveToNext()) add(PendingItem(cursor.getLong(0), cursor.getString(1))) }
        }
    }

    fun recordRestore(db: SQLiteDatabase, itemIds: Set<Long>) {
        if (itemIds.isEmpty()) return
        check(db.inTransaction())
        // Create lazily so the portable backup schema and DB version are unchanged.
        db.execSQL("CREATE TABLE IF NOT EXISTS reminder_recovery(item_id INTEGER PRIMARY KEY, generation TEXT NOT NULL)")
        val generation = UUID.randomUUID().toString()
        db.compileStatement("REPLACE INTO reminder_recovery(item_id, generation) VALUES (?, ?)").use { insert ->
            insert.bindString(2, generation)
            itemIds.forEach { id ->
                insert.bindLong(1, id)
                insert.executeInsert()
            }
        }
    }

    fun hasPending(db: SQLiteDatabase): Boolean = tableExists(db) &&
        db.rawQuery("SELECT 1 FROM reminder_recovery LIMIT 1", null).use { it.moveToFirst() }

    /** Attempt each job once, leaving failures and any concurrent replacements for retry. */
    fun drain(db: SQLiteDatabase, onlyItemId: Long? = null, reconcile: (Long) -> Unit): Boolean = synchronized(drainLock) {
        if (!tableExists(db)) return@synchronized true
        val where = if (onlyItemId == null) "" else " WHERE item_id = ?"
        val args = onlyItemId?.let { arrayOf(it.toString()) }
        val pending = db.rawQuery("SELECT item_id, generation FROM reminder_recovery$where ORDER BY item_id", args)
            .use { cursor -> buildList { while (cursor.moveToNext()) add(cursor.getLong(0) to cursor.getString(1)) } }
        for ((id, generation) in pending) {
            try {
                reconcile(id)
                db.delete("reminder_recovery", "item_id = ? AND generation = ?", arrayOf(id.toString(), generation))
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                AppLogger.e("Reminder $id reconciliation failed: ${error.javaClass.simpleName}")
            }
        }
        if (pending.isNotEmpty() || onlyItemId != null) notifyChanged()
        // Another writer may have replaced this same generation during the platform call.
        db.rawQuery("SELECT 1 FROM reminder_recovery$where LIMIT 1", args).use { !it.moveToFirst() }
    }

    private fun tableExists(db: SQLiteDatabase): Boolean = db.rawQuery(
        "SELECT 1 FROM sqlite_master WHERE type = 'table' AND name = 'reminder_recovery'", null
    ).use { it.moveToFirst() }
}
