package com.example.qqaihelper.filter

import com.example.qqaihelper.data.CaptureRule
import com.example.qqaihelper.data.RuleStats
import java.time.LocalDate
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal data class CapturedNotification(val app: String, val title: String, val message: String, val day: LocalDate)

internal class NotificationBatchProcessor(private val genericFilter: GenericFilter) {
    suspend fun process(
        current: CaptureRule?,
        entries: List<CapturedNotification>,
        record: (LocalDate, RuleStats) -> Unit,
        deliver: suspend (CapturedNotification) -> Unit
    ) {
        if (current?.enabled != true) return
        val pending = entries.filter { entry ->
            currentCoroutineContext().ensureActive()
            when (NotificationPipeline.route(current, entry.message)) {
                FilterDecision.DROP -> false
                FilterDecision.GENERIC -> true
                FilterDecision.ANALYZE -> {
                    if (NotificationPipeline.matchesKeywords(current, entry.message)) {
                        record(entry.day, RuleStats(keywordHit = 1))
                    }
                    deliver(entry)
                    false
                }
            }
        }
        val decisions = genericFilter.filter(current, pending.map { it.message })
        pending.forEachIndexed { index, entry ->
            currentCoroutineContext().ensureActive()
            val keep = decisions.getOrNull(index)?.keep != false
            record(entry.day, RuleStats(genericJudged = 1, genericKept = if (keep) 1 else 0))
            if (keep) deliver(entry)
        }
    }
}
