package com.example.qqaihelper.reminder

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.example.qqaihelper.HomeActivity
import androidx.core.app.NotificationManagerCompat
import com.example.qqaihelper.AppLogger

/** Revalidates the database row at delivery time; stale alarms never notify. */
class ReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val snooze = intent.action == ReminderScheduler.ACTION_SNOOZE
        if (!snooze && intent.action != ReminderScheduler.ACTION_REMINDER) return
        val itemId = intent.getLongExtra(ReminderScheduler.EXTRA_ITEM_ID, -1)
        val triggerAt = intent.getLongExtra(ReminderScheduler.EXTRA_TRIGGER_AT, -1)
        val reminderId = intent.getLongExtra(ReminderScheduler.EXTRA_REMINDER_ID, -1)
        if (itemId < 0 || reminderId < 0 || triggerAt < 0 || triggerAt > System.currentTimeMillis()) return
        val result = goAsync()
        Thread {
            try {
                val graph = HomeActivity.graphFor(context)
                val db = graph.helper.writableDatabase
                val scheduler = ReminderScheduler(context)
                val now = System.currentTimeMillis()
                if (snooze) {
                    val id = ReminderStore.snooze(db, itemId, reminderId, triggerAt, now) ?: return@Thread
                    try {
                        if (scheduler.reconcileReminder(id) != ReminderScheduler.Result.NOT_SCHEDULED) {
                            NotificationManagerCompat.from(context).cancel(itemId.hashCode())
                        }
                    } catch (error: RuntimeException) {
                        ReminderStore.markFailed(db, id)
                        throw error
                    }
                    return@Thread
                }
                val delivery = ReminderStore.consumeDue(
                    db, reminderId, triggerAt, now, java.time.ZoneId.systemDefault(), expectedItemId = itemId
                ) ?: return@Thread
                val item = graph.items.get(itemId) ?: return@Thread
                if (!ReminderStore.eligible(db, itemId)) return@Thread
                val row = ReminderStore.get(db, reminderId) ?: return@Thread
                val replay = intent.getBooleanExtra(ReminderScheduler.EXTRA_RESTORE_REPLAY, false)
                ReminderNotifier.showReminder(context, item, reminderId, triggerAt, row.label, onlyAlertOnce = replay)
                if (delivery.recurring) scheduler.reconcileReminder(reminderId)
            } catch (error: RuntimeException) {
                AppLogger.e("本地提醒执行失败：${error.javaClass.simpleName}")
            } finally {
                result?.finish()
            }
        }.start()
    }
}
