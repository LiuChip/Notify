package com.example.qqaihelper.data

import android.content.Context
import android.content.pm.ApplicationInfo
import com.example.qqaihelper.AppLogger
import com.example.qqaihelper.agent.AgentRunStore
import com.example.qqaihelper.agent.ChangeTransactionStore
import com.example.qqaihelper.reminder.ReminderRecoveryWorker
import com.example.qqaihelper.tools.ToolHealthScheduler
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Owns cold-start recovery and recurring background-work registration. */
internal class RuntimeGraph(
    private val appContext: Context,
    private val clock: Clock,
    private val helper: ScheduleDbHelper,
    private val agentRuns: AgentRunStore,
    private val modelUsage: ModelUsageStore,
    private val notificationProcessing: NotificationProcessingStore,
    private val changeTransactions: ChangeTransactionStore,
    private val toolGraph: ToolGraph,
) {
    private val isDebugBuild = appContext.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0
    private val coldStartMutex = Mutex()
    private val coldStartDone = AtomicBoolean(false)

    /** Runs once per process. A failed stage can be retried on the next launch. */
    suspend fun ensureColdStart(): LegacyMemoMigrator.MigrationResult = coldStartMutex.withLock {
        if (coldStartDone.get()) return@withLock LegacyMemoMigrator.MigrationResult(0, emptyList())

        val migration = withContext(Dispatchers.IO) {
            ApplicationBackup(appContext, helper).recoverInterruptedRestore()
            LegacyMemoMigrator(appContext, helper, clock).migrateIfNeeded().also {
                agentRuns.expirePendingApprovals(clock.now())
                agentRuns.markInterrupted(clock.now())
                agentRuns.cleanup(clock.now())
                modelUsage.cleanup(clock.now())
                notificationProcessing.markInterrupted(clock.now())
                notificationProcessing.cleanup(clock.now())
                changeTransactions.recoverInterruptedProposals()
            }
        }
        if (migration.count > 0) AppLogger.d("冷启动迁移旧备忘 ${migration.count} 条")

        try {
            MaintenanceScheduler.schedule(appContext)
        } catch (error: Exception) {
            AppLogger.e("每日维护调度失败", error)
        }
        if (isDebugBuild) {
            try {
                withContext(Dispatchers.IO) { toolGraph.installDebugHealthSample() }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                AppLogger.e("Tool health sample installation failed: ${error.javaClass.simpleName}")
            }
            try {
                ToolHealthScheduler.schedule(appContext)
            } catch (error: Exception) {
                AppLogger.e("Tool health scheduling failed: ${error.javaClass.simpleName}")
            }
        }
        try {
            withContext(Dispatchers.IO) { ReminderRecoveryWorker.enqueueIfPending(appContext, helper) }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            AppLogger.e("还原后提醒恢复调度失败: ${error.javaClass.simpleName}")
        }
        coldStartDone.set(true)
        migration
    }
}
