package com.example.qqaihelper.data

import android.content.Context
import com.example.qqaihelper.AppLogger
import com.example.qqaihelper.ai.AnalysisCoordinator
import com.example.qqaihelper.ai.DecisionApplier
import com.example.qqaihelper.ai.DeferredLlmClient
import com.example.qqaihelper.ai.LlmClient
import com.example.qqaihelper.ai.ModelUsageReport
import com.example.qqaihelper.ai.OpenAiCompatibleClient
import com.example.qqaihelper.reminder.ReminderScheduler

/** Owns model-provider clients and the analysis/write boundary. */
internal class ModelGraph(
    private val appContext: Context,
    private val clock: Clock,
    private val data: DataGraph,
) {
    fun usageReporter(): (ModelUsageReport) -> Unit = { report ->
        try {
            data.modelUsage.record(
                report.model,
                report.purpose,
                report.provider,
                report.success,
                clock.now(),
                report.tokens?.promptTokens,
                report.tokens?.completionTokens,
                report.tokens?.totalTokens,
            )
        } catch (_: Exception) {
            AppLogger.e("模型调用统计写入失败")
        }
    }

    fun trackedModelClient(purpose: String): LlmClient = DeferredLlmClient {
        OpenAiCompatibleClient.from(appContext, purpose, usageReporter())
    }

    val analysisCoordinator by lazy {
        AnalysisCoordinator(
            data.items,
            data.profiles,
            trackedModelClient("analysis"),
            clock,
            notificationClient = trackedModelClient("notification"),
            documentClient = trackedModelClient("document"),
        )
    }

    val decisionApplier by lazy {
        val scheduler = ReminderScheduler(appContext)
        DecisionApplier(
            itemRepository = data.items,
            eventRepository = data.events,
            draftRepository = data.drafts,
            helper = data.helper,
            clock = clock,
            reminderSync = { item -> scheduler.sync(item) },
        )
    }
}
