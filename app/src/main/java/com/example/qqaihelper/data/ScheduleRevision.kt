package com.example.qqaihelper.data

import android.database.DatabaseUtils
import android.database.sqlite.SQLiteDatabase

/**
 * A local invalidation token, not a count of user actions. Multiple changed rows can
 * advance it in a single commit. Triggers include writes from other connections and
 * the packaged Python tools. Rollback discards both the row changes and the counter.
 */
internal object ScheduleRevision {
    fun read(db: SQLiteDatabase): Long =
        DatabaseUtils.longForQuery(db, "SELECT revision FROM schedule_revision WHERE id=1", null)

    fun install(db: SQLiteDatabase) = db.inTransaction {
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS schedule_revision (" +
                "id INTEGER PRIMARY KEY CHECK(id=1), revision INTEGER NOT NULL)"
        )
        db.execSQL("INSERT OR IGNORE INTO schedule_revision(id,revision) VALUES(1,0)")
        for (table in listOf("item", "event")) {
            // Upgraded installations can have a different column order. Use null-safe
            // comparison so clearing a field invalidates a run but touching timestamps does not.
            val columns = db.rawQuery("PRAGMA table_info($table)", null).use { rows ->
                val name = rows.getColumnIndexOrThrow("name")
                buildList {
                    while (rows.moveToNext()) {
                        val column = rows.getString(name)
                        if (column != "updated_at" && column != "created_at") add(column)
                    }
                }
            }
            if (columns.isEmpty()) continue
            watch(db, table, "INSERT")
            watch(db, table, "DELETE")
            watch(db, table, "UPDATE", columns.joinToString(" OR ") { column ->
                val quoted = "\"" + column.replace("\"", "\"\"") + "\""
                "OLD.$quoted IS NOT NEW.$quoted"
            })
        }
        // Automatic alarms follow their item. Delivery bookkeeping and request codes
        // do not change a user's reminder choices.
        watch(db, "reminder", "INSERT", "NEW.explicit=1")
        watch(db, "reminder", "DELETE", "OLD.explicit=1")
        watch(db, "reminder", "UPDATE", """
            (OLD.explicit=1 OR NEW.explicit=1) AND (
                OLD.explicit IS NOT NEW.explicit OR OLD.item_id IS NOT NEW.item_id OR
                OLD.trigger_at IS NOT NEW.trigger_at OR OLD.label IS NOT NEW.label OR
                OLD.recurrence_rule IS NOT NEW.recurrence_rule OR OLD.local_time IS NOT NEW.local_time OR
                (OLD.status='canceled') IS NOT (NEW.status='canceled')
            )
        """.trimIndent())
    }

    private fun watch(db: SQLiteDatabase, table: String, action: String, condition: String? = null) {
        val predicate = condition?.let { "WHEN $it" }.orEmpty()
        db.execSQL(
            """CREATE TRIGGER IF NOT EXISTS schedule_revision_${table}_$action
               AFTER $action ON $table $predicate
               BEGIN
                   UPDATE schedule_revision SET revision = revision + 1 WHERE id=1;
               END"""
        )
    }
}
