package com.example.qqaihelper.reminder

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import android.os.Build
import androidx.core.app.NotificationManagerCompat
import com.example.qqaihelper.data.Item
import com.example.qqaihelper.HomeActivity
import com.example.qqaihelper.data.inTransaction
import kotlinx.coroutines.CancellationException

/** Schedules one-shot local reminders for open tasks. */
class ReminderScheduler(private val context: Context) {
    private val alarms = context.getSystemService(AlarmManager::class.java)

    fun sync(item: Item) = reconcile(item.id)

    fun reconcile(itemId: Long) = reconcile(HomeActivity.graphFor(context).helper.readableDatabase, itemId)

    internal data class ChangeResult(val pending: Boolean, val results: Map<Long, Result>)

    /** The caller records the item in reminder_recovery in the same transaction as the edit.
     * Only acknowledge this generation after all cancellations and installs have succeeded. */
    internal fun reconcileChange(db: SQLiteDatabase, itemId: Long): ChangeResult {
        val installed = mutableMapOf<Long, Result>()
        val completed = try {
            ReminderRecoveryStore.drain(db, itemId) { id ->
                reconcileRows(db, id, restoreReplay = false, installed = installed)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: RuntimeException) {
            // A database failure after commit must not be reported as a failed edit.
            ReminderRecoveryStore.notifyChanged()
            false
        }
        return ChangeResult(!completed, installed)
    }

    internal fun reconcile(db: SQLiteDatabase, itemId: Long, restoreReplay: Boolean = false) {
        try {
            reconcileRows(db, itemId, restoreReplay)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: RuntimeException) {
            // Manual edits do not necessarily have a pre-existing recovery entry.
            if (!restoreReplay) {
                db.inTransaction { ReminderRecoveryStore.recordRestore(db, setOf(itemId)) }
                ReminderRecoveryStore.notifyChanged()
            }
            throw failure
        }
    }

    private fun reconcileRows(
        db: SQLiteDatabase, itemId: Long, restoreReplay: Boolean,
        installed: MutableMap<Long, Result>? = null,
    ) = synchronized(RECONCILE_LOCK) {
        val rows = ReminderStore.list(db, itemId)
        val deadline = ReminderStore.currentTrigger(db, itemId)
        // A failed platform call must not block independent reminders on this item.
        var failure: RuntimeException? = null
        fun attempt(operation: () -> Unit) {
            try {
                operation()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: RuntimeException) {
                if (failure == null) failure = error
            }
        }
        if (deadline == null) attempt { cancelDeadline(itemId) }
        rows.forEach { row ->
            if (row.status != "scheduled" || !row.explicit && deadline == null) {
                if (row.explicit) attempt { cancelReminder(row) }
                return@forEach
            }
            val triggerAt = ReminderStore.currentReminderTrigger(db, row.id)
            if (triggerAt == null) {
                attempt { cancelReminder(row) }
                return@forEach
            }
            // Do not discard a valid inexact alarm just because its nominal time has passed.
            val overdue = triggerAt <= System.currentTimeMillis()
            if (!overdue || restoreReplay) attempt {
                val result = install(row, triggerAt, overdue)
                installed?.put(row.id, result)
            }
        }
        failure?.let { throw it }
        Unit
    }

    fun reconcileEvent(eventId: Long) {
        val db = HomeActivity.graphFor(context).helper.readableDatabase
        ReminderStore.eventTaskIds(db, eventId).forEach(::reconcile)
    }

    /** Rebuild all stored platform alarms after process-independent events such as device boot. */
    internal fun reconcileAll(db: SQLiteDatabase, restoreReplay: Boolean = false) {
        ReminderStore.list(db).asSequence().filter { it.status == "scheduled" }.map { it.itemId }.distinct()
            .forEach { reconcile(db, it, restoreReplay) }
    }

    internal fun rebaseRecurring(db: SQLiteDatabase, now: Long = System.currentTimeMillis()) {
        ReminderStore.rebaseRecurring(db, now, java.time.ZoneId.systemDefault())
        reconcileAll(db)
    }

    enum class Result { EXACT, INEXACT, NOT_SCHEDULED }

    fun reconcileReminder(reminderId: Long): Result =
        reconcileReminder(HomeActivity.graphFor(context).helper.readableDatabase, reminderId)

    internal fun reconcileReminder(db: SQLiteDatabase, reminderId: Long): Result = synchronized(RECONCILE_LOCK) {
        val row = ReminderStore.get(db, reminderId) ?: return@synchronized Result.NOT_SCHEDULED
        val triggerAt = ReminderStore.currentReminderTrigger(db, reminderId)
            ?: return@synchronized Result.NOT_SCHEDULED
        install(row, triggerAt, restoreReplay = false)
    }

    private fun install(row: ReminderStore.Reminder, triggerAt: Long, restoreReplay: Boolean): Result {
        val pending = requireNotNull(reminderIntent(
            row.itemId, row.id, row.requestCode, row.explicit, PendingIntent.FLAG_UPDATE_CURRENT, triggerAt, restoreReplay
        ))
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S || alarms.canScheduleExactAlarms()) {
            try {
                alarms.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pending)
                return Result.EXACT
            } catch (denied: SecurityException) {
                // The user can revoke exact-alarm access between the check and the Binder call.
                if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) throw denied
            }
        }
        alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pending)
        notifyInexactFallback()
        return Result.INEXACT
    }

    fun cancelReminder(row: ReminderStore.Reminder) = synchronized(RECONCILE_LOCK) {
        cancelPending(reminderIntent(row.itemId, row.id, row.requestCode, row.explicit, PendingIntent.FLAG_NO_CREATE))
    }

    fun cancel(itemId: Long) = synchronized(RECONCILE_LOCK) {
        cancelDeadline(itemId)
        val db = HomeActivity.graphFor(context).helper.readableDatabase
        ReminderStore.list(db, itemId).filter { it.explicit }.forEach(::cancelReminder)
    }

    private fun cancelDeadline(itemId: Long) {
        cancelPending(reminderIntent(itemId, 0L, itemId.hashCode(), false, PendingIntent.FLAG_NO_CREATE))
    }

    private fun cancelPending(pending: PendingIntent?) {
        if (pending == null) return
        alarms.cancel(pending)
        pending.cancel()
    }

    /** API31+ 降级为系统允许的近似提醒，必须让用户知道可能不准点。 */
    private fun notifyInexactFallback() {
        ReminderFallbackStore(context).markInexact()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            !NotificationManagerCompat.from(context).areNotificationsEnabled()) return
        ReminderNotifier.showInexactFallback(context)
    }

    private fun reminderIntent(
        itemId: Long, reminderId: Long, requestCode: Int, custom: Boolean,
        extraFlags: Int, triggerAt: Long? = null, restoreReplay: Boolean = false,
    ): PendingIntent? = PendingIntent.getBroadcast(
        context,
        // A deadline row can be deleted before post-commit reconciliation. Its platform
        // identity must therefore be derivable from the item alone, even with custom alarms.
        if (custom) requestCode else itemId.hashCode(),
        Intent(context, ReminderReceiver::class.java).setAction(ACTION_REMINDER).setPackage(context.packageName)
            .setData(Uri.parse(if (custom) "notify://reminder/$reminderId" else "notify://deadline/$itemId"))
            .putExtra(EXTRA_ITEM_ID, itemId).putExtra(EXTRA_REMINDER_ID, reminderId).apply {
                triggerAt?.let { putExtra(EXTRA_TRIGGER_AT, it) }
                if (restoreReplay) putExtra(EXTRA_RESTORE_REPLAY, true)
            },
        PendingIntent.FLAG_IMMUTABLE or extraFlags
    )

    companion object {
        private val RECONCILE_LOCK = Any()
        const val ACTION_REMINDER = "com.github.liuchip.notify.action.REMINDER"
        internal const val ACTION_SNOOZE = "com.github.liuchip.notify.action.SNOOZE"
        const val EXTRA_ITEM_ID = "itemId"
        const val EXTRA_REMINDER_ID = "reminderId"
        const val EXTRA_TRIGGER_AT = "triggerAt"
        internal const val EXTRA_RESTORE_REPLAY = "restoreReplay"
    }
}
