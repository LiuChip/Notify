package com.example.qqaihelper.tools

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import java.time.Duration

/** Registers background health checks separately from ordinary schedule maintenance. */
internal object ToolHealthScheduler {
    private const val WORK_NAME = "builtin_tool_health"

    fun schedule(context: Context) {
        val constraints = Constraints.Builder()
            .setRequiresCharging(true)
            .setRequiresDeviceIdle(true)
            .build()
        val request = PeriodicWorkRequestBuilder<ToolHealthWorker>(Duration.ofDays(1))
            .setConstraints(constraints)
            .build()
        WorkManager.getInstance(context).enqueueUniquePeriodicWork(
            WORK_NAME, ExistingPeriodicWorkPolicy.UPDATE, request,
        )
    }
}

class ToolHealthWorker(context: Context, parameters: WorkerParameters) :
    CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result {
        // There is no verified production Python runtime in the APK yet. Do not
        // run scripts or record artificial health results in builds without it.
        return Result.success()
    }
}
