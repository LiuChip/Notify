package com.example.qqaihelper.reminder

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.example.qqaihelper.AppLogger
import com.example.qqaihelper.HomeActivity
import com.example.qqaihelper.data.ScheduleDbHelper
import com.example.qqaihelper.data.inTransaction
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Try the durable queue first; if admission fails, reconcile once in this process. */
internal suspend fun recoverOrganizerReminders(enqueue: suspend () -> Unit, drain: () -> Unit) {
    try {
        enqueue()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        AppLogger.e("Organizer reminder enqueue failed: ${error.javaClass.simpleName}")
        try {
            drain()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (recoveryError: Exception) {
            // Durable rows remain available for the next recovery attempt.
            AppLogger.e("Organizer reminder fallback failed: ${recoveryError.javaClass.simpleName}")
        }
    }
}

class ReminderRecoveryWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        try {
            val helper = HomeActivity.graphFor(applicationContext).helper
            if (drain(applicationContext, helper)) Result.success() else Result.retry()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            AppLogger.e("Restore reminder recovery failed: ${error.javaClass.simpleName}")
            Result.retry()
        }
    }

    companion object {
        internal const val WORK_NAME = "restore-reminder-recovery"

        internal fun enqueueIfPending(context: Context, helper: ScheduleDbHelper): androidx.work.Operation? {
            if (!ReminderRecoveryStore.hasPending(helper.readableDatabase)) return null
            // KEEP could drop a restore committed after a running worker took its snapshot.
            return WorkManager.getInstance(context).enqueueUniqueWork(
                WORK_NAME,
                ExistingWorkPolicy.APPEND_OR_REPLACE,
                OneTimeWorkRequestBuilder<ReminderRecoveryWorker>().build()
            )
        }

        internal fun drain(context: Context, helper: ScheduleDbHelper, onlyItemId: Long? = null): Boolean {
            val scheduler = ReminderScheduler(context)
            val db = helper.writableDatabase
            return ReminderRecoveryStore.drain(db, onlyItemId) { itemId ->
                // Python can pause reminders during organization. Resume them using the device's
                // local recurrence rules when undo or a later move makes the item eligible again.
                if (ReminderStore.list(db, itemId).any { it.explicit && it.status == "paused" }) {
                    db.inTransaction { ReminderStore.record(db, itemId, System.currentTimeMillis()) }
                }
                scheduler.reconcile(db, itemId, restoreReplay = true)
            }
        }
    }
}
