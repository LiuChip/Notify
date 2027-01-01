package com.example.qqaihelper.reminder

import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase
import com.example.qqaihelper.data.Item
import com.example.qqaihelper.data.ScheduleTime
import com.example.qqaihelper.data.inTransaction
import java.time.ZoneId

/** SQLite source of truth for reminders; AlarmManager IPC stays outside the DB transaction. */
object ReminderStore {
    private const val ELIGIBLE = "i.type IN ('task','schedule') AND i.done = 0 AND i.deleted_at IS NULL " +
        "AND i.merged_into IS NULL AND (e.status IS NULL OR e.status != 'archived')"
    private const val AUTO_TRIGGER = "COALESCE(i.next_occurrence, i.due_at, CASE WHEN i.type = 'schedule' AND i.due_inferred = 0 THEN i.due END)"
    private const val RECURRING_DELIVERY = "recurring_reminder_delivered"
    private const val JOINED_ITEMS = "FROM item i LEFT JOIN event e ON e.id = i.event_id"

    data class Spec(
        val triggerAt: String,
        val label: String? = null,
        val recurrenceRule: String? = null,
        val localTime: String? = null,
    )

    data class Reminder(
        val id: Long,
        val itemId: Long,
        val triggerAt: String,
        val requestCode: Int,
        val status: String,
        val label: String?,
        val explicit: Boolean = false,
        val recurrenceRule: String? = null,
        val localTime: String? = null,
    )

    data class Delivery(val itemId: Long, val recurring: Boolean)

    fun record(db: SQLiteDatabase, item: Item, nowMillis: Long) = record(db, item.id, nowMillis)

    fun record(db: SQLiteDatabase, itemId: Long, nowMillis: Long) {
        val id = arrayOf(itemId.toString())
        val autoTrigger = db.rawQuery(
            "SELECT $AUTO_TRIGGER $JOINED_ITEMS WHERE i.id=? AND $ELIGIBLE", id
        ).use { cursor ->
            if (!cursor.moveToFirst()) {
                // Retain explicit alarm identities while an item is completed, removed or archived.
                db.update("reminder", ContentValues().apply { put("status", "paused") },
                    "item_id=? AND explicit=1 AND status='scheduled'", id)
                db.delete("reminder", "item_id=? AND explicit=0 AND status!='canceled'", id)
                return
            }
            cursor.getString(0)
        }
        val now = ScheduleTime.iso(nowMillis)
        val rows = list(db, itemId)
        rows.filter { it.explicit && it.status == "paused" }.forEach { row ->
            val next = when {
                row.triggerAt >= now -> row.triggerAt
                row.recurrenceRule == null -> null
                else -> ReminderRecurrence.nextIso(
                    nowMillis, row.recurrenceRule, requireNotNull(row.localTime), ZoneId.systemDefault()
                )
            }
            db.update("reminder", ContentValues().apply {
                put("status", if (next == null) "expired" else "scheduled")
                if (next != null) put("trigger_at", next)
            }, "id=? AND status='paused'", arrayOf(row.id.toString()))
        }
        // A cancellation belongs to this deadline, including after unrelated edits or restore.
        // Leave an unchanged inexact alarm alone even if it is awaiting late delivery.
        if (rows.any { !it.explicit && it.triggerAt == autoTrigger && it.status != "canceled" }) return
        db.delete("reminder", "item_id=? AND explicit=0 AND status!='canceled'", id)
        if (rows.any { !it.explicit && it.triggerAt == autoTrigger && it.status == "canceled" }) return
        if (autoTrigger == null || autoTrigger < now) return
        db.insertOrThrow("reminder", null, ContentValues().apply {
            put("item_id", itemId)
            put("trigger_at", autoTrigger)
            put("request_code", freeRequestCode(db, itemId.hashCode()))
            put("status", "scheduled")
            put("explicit", 0)
        })
    }

    private fun freeRequestCode(db: SQLiteDatabase, preferred: Int): Int {
        var candidate = preferred
        while (db.rawQuery("SELECT 1 FROM reminder WHERE request_code=?", arrayOf(candidate.toString()))
                .use { it.moveToFirst() }) candidate++
        return candidate
    }

    internal fun eligible(db: SQLiteDatabase, itemId: Long): Boolean =
        db.rawQuery("SELECT 1 $JOINED_ITEMS WHERE i.id=? AND $ELIGIBLE", arrayOf(itemId.toString()))
            .use { it.moveToFirst() }

    fun list(db: SQLiteDatabase, itemId: Long? = null): List<Reminder> {
        return if (itemId == null) query(db, "", emptyArray())
        else query(db, " WHERE item_id = ?", arrayOf(itemId.toString()))
    }

    /** One query for all cards. UNION removes equal automatic and explicit trigger times. */
    internal fun timesInWindow(db: SQLiteDatabase, start: String, end: String): Map<Long, List<String>> {
        val sql = """
            SELECT r.item_id, r.trigger_at
            $JOINED_ITEMS JOIN reminder r ON r.item_id=i.id
            WHERE $ELIGIBLE AND (r.explicit=1 OR r.trigger_at=$AUTO_TRIGGER)
              AND r.status IN ('scheduled','delivered') AND r.trigger_at >= ? AND r.trigger_at < ?
            UNION
            SELECT a.item_id, a.reason
            $JOINED_ITEMS JOIN audit_log a ON a.item_id=i.id
            WHERE $ELIGIBLE AND a.action='$RECURRING_DELIVERY' AND a.reason >= ? AND a.reason < ?
            ORDER BY 1, 2
        """.trimIndent()
        val times = mutableMapOf<Long, MutableList<String>>()
        db.rawQuery(sql, arrayOf(start, end, start, end)).use { cursor ->
            while (cursor.moveToNext()) {
                val trigger = cursor.getString(1)
                if (ScheduleTime.PATTERN.matches(trigger)) {
                    times.getOrPut(cursor.getLong(0)) { mutableListOf() }.add(trigger)
                }
            }
        }
        return times
    }

    internal fun get(db: SQLiteDatabase, reminderId: Long): Reminder? =
        query(db, " WHERE id = ?", arrayOf(reminderId.toString())).singleOrNull()

    private fun query(db: SQLiteDatabase, where: String, args: Array<String>): List<Reminder> {
        return db.rawQuery("SELECT id,item_id,trigger_at,request_code,status,label,explicit,recurrence_rule,local_time FROM reminder$where ORDER BY trigger_at,id", args).use { cursor ->
            buildList {
                while (cursor.moveToNext()) add(Reminder(
                    cursor.getLong(0), cursor.getLong(1), cursor.getString(2), cursor.getInt(3), cursor.getString(4),
                    if (cursor.isNull(5)) null else cursor.getString(5), cursor.getInt(6) != 0,
                    if (cursor.isNull(7)) null else cursor.getString(7), if (cursor.isNull(8)) null else cursor.getString(8),
                ))
            }
        }
    }

    fun create(
        db: SQLiteDatabase, itemId: Long, spec: Spec,
        requestCode: Int = freeRequestCode(db, (System.nanoTime() xor itemId).toInt()),
    ): Long {
        val rule = spec.recurrenceRule?.let(ReminderRecurrence::normalize)
        if (rule == null) require(spec.localTime == null) else {
            require(!spec.localTime.isNullOrBlank())
            java.time.LocalTime.parse(spec.localTime)
        }
        ScheduleTime.epoch(spec.triggerAt)
        require(eligible(db, itemId)) { "item is not eligible for reminders" }
        return db.insertOrThrow("reminder", null, android.content.ContentValues().apply {
            put("item_id", itemId); put("trigger_at", spec.triggerAt); put("request_code", requestCode)
            put("status", "scheduled"); put("label", spec.label); put("explicit", 1)
            put("recurrence_rule", rule); put("local_time", spec.localTime)
        })
    }

    fun create(db: SQLiteDatabase, itemId: Long, triggerAt: String, requestCode: Int, label: String? = null): Long {
        return create(db, itemId, Spec(triggerAt, label), requestCode)
    }

    /** A notification action creates a one-off delay, leaving the next recurrence untouched. */
    internal fun snooze(
        db: SQLiteDatabase, itemId: Long, reminderId: Long, deliveredAt: Long, now: Long,
    ): Long? = db.inTransaction {
        if (!eligible(db, itemId) || deliveredAt > now) return@inTransaction null
        val source = list(db, itemId).singleOrNull { it.id == reminderId } ?: return@inTransaction null
        val current = ScheduleTime.epoch(source.triggerAt)
        val wasDelivered = source.status == "delivered" && current == deliveredAt
        val advanced = source.status == "scheduled" && source.recurrenceRule != null && current > deliveredAt
        if (!wasDelivered && !advanced) return@inTransaction null
        create(db, itemId, Spec(ScheduleTime.iso(now + SNOOZE_MINUTES * 60_000L), source.label))
    }

    internal const val SNOOZE_MINUTES = 10

    fun cancel(db: SQLiteDatabase, reminderId: Long): Boolean = db.update(
        "reminder", ContentValues().apply { put("status", "canceled") },
        "id = ? AND status IN ('scheduled','paused')", arrayOf(reminderId.toString())
    ) == 1

    fun cancelForItem(db: SQLiteDatabase, itemId: Long): Int = db.update(
        "reminder", android.content.ContentValues().apply { put("status", "canceled") },
        "item_id = ? AND status IN ('scheduled','paused')", arrayOf(itemId.toString())
    )

    fun currentReminderTrigger(db: SQLiteDatabase, reminderId: Long): Long? = db.rawQuery(
        """SELECT r.trigger_at $JOINED_ITEMS JOIN reminder r ON r.item_id=i.id
           WHERE r.id=? AND r.status='scheduled' AND $ELIGIBLE AND (r.explicit=1 OR r.trigger_at=$AUTO_TRIGGER)""", arrayOf(reminderId.toString())
    ).use { cursor -> if (cursor.moveToFirst()) runCatching { ScheduleTime.epoch(cursor.getString(0)) }.getOrNull() else null }

    internal fun markFailed(db: SQLiteDatabase, reminderId: Long) = db.update(
        "reminder", ContentValues().apply { put("status", "failed") },
        "id=? AND status='scheduled'", arrayOf(reminderId.toString())
    )

    fun markDelivered(db: SQLiteDatabase, reminderId: Long): Boolean = db.update(
        "reminder", android.content.ContentValues().apply { put("status", "delivered") },
        "id=? AND status='scheduled'", arrayOf(reminderId.toString())
    ) == 1

    /** Advance repeating reminders durably before handing the next alarm to AlarmManager. */
    fun consumeDue(
        db: SQLiteDatabase, reminderId: Long, expectedTrigger: Long, now: Long, zone: ZoneId,
        expectedItemId: Long? = null,
    ): Delivery? = db.inTransaction {
        val row = db.rawQuery(
            """SELECT r.item_id,r.trigger_at,r.status,r.recurrence_rule,r.local_time
               $JOINED_ITEMS JOIN reminder r ON r.item_id=i.id
               WHERE r.id=? AND $ELIGIBLE AND (r.explicit=1 OR r.trigger_at=$AUTO_TRIGGER)""",
            arrayOf(reminderId.toString())
        ).use { cursor ->
            if (!cursor.moveToFirst() || cursor.getString(2) != "scheduled" ||
                runCatching { ScheduleTime.epoch(cursor.getString(1)) }.getOrNull() != expectedTrigger || now < expectedTrigger
            ) null else Triple(
                cursor.getLong(0), if (cursor.isNull(3)) null else cursor.getString(3),
                if (cursor.isNull(4)) null else cursor.getString(4),
            )
        } ?: return@inTransaction null
        val (itemId, rule, localTime) = row
        if (expectedItemId != null && itemId != expectedItemId) return@inTransaction null
        if (rule == null) {
            if (!markDelivered(db, reminderId)) return@inTransaction null
            Delivery(itemId, recurring = false)
        } else {
            val next = ReminderRecurrence.nextIso(now, rule, requireNotNull(localTime), zone)
            val changed = db.update("reminder", android.content.ContentValues().apply { put("trigger_at", next) },
                "id=? AND status='scheduled' AND trigger_at=?", arrayOf(reminderId.toString(), ScheduleTime.iso(expectedTrigger)))
            if (changed != 1) return@inTransaction null
            // Advancing in place must not erase the occurrence from Today. Persist its scheduled
            // time in the same transaction without creating another alarm or reminder identity.
            db.insertOrThrow("audit_log", null, ContentValues().apply {
                put("action", RECURRING_DELIVERY)
                put("item_id", itemId)
                put("reason", ScheduleTime.iso(expectedTrigger))
                put("created_at", ScheduleTime.iso(now))
            })
            Delivery(itemId, recurring = true)
        }
    }

    /** Rebase wall-clock reminders after a system time or timezone change. */
    fun rebaseRecurring(db: SQLiteDatabase, now: Long, zone: ZoneId): Int = list(db)
        .filter { it.status == "scheduled" && it.recurrenceRule != null }
        .sumOf { reminder ->
            val next = ReminderRecurrence.nextIso(now, requireNotNull(reminder.recurrenceRule), requireNotNull(reminder.localTime), zone)
            db.update("reminder", android.content.ContentValues().apply { put("trigger_at", next) },
                "id=? AND status='scheduled'", arrayOf(reminder.id.toString()))
        }

    fun recordEvent(db: SQLiteDatabase, eventId: Long, nowMillis: Long): List<Long> =
        eventTaskIds(db, eventId).also { ids -> ids.forEach { record(db, it, nowMillis) } }

    internal fun eventTaskIds(db: SQLiteDatabase, eventId: Long): List<Long> = db.rawQuery(
        "SELECT id FROM item WHERE event_id = ? AND type IN ('task','schedule')", arrayOf(eventId.toString())
    ).use { cursor -> buildList { while (cursor.moveToNext()) add(cursor.getLong(0)) } }

    internal fun currentTrigger(db: SQLiteDatabase, itemId: Long): Long? = db.rawQuery(
        """SELECT MIN(r.trigger_at) $JOINED_ITEMS JOIN reminder r ON r.item_id = i.id
           WHERE i.id = ? AND $ELIGIBLE AND r.explicit=0 AND r.status = 'scheduled' AND r.trigger_at = $AUTO_TRIGGER""",
        arrayOf(itemId.toString())
    ).use { cursor ->
        if (cursor.moveToFirst()) runCatching { ScheduleTime.epoch(cursor.getString(0)) }.getOrNull() else null
    }
}
