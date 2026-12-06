package com.example.qqaihelper.filter

import com.example.qqaihelper.data.CaptureRule
import com.example.qqaihelper.data.KeywordMode

internal enum class FilterDecision { DROP, ANALYZE, GENERIC }

internal object NotificationPipeline {
    fun route(rule: CaptureRule?, message: String): FilterDecision {
        if (rule == null || !rule.enabled) return FilterDecision.DROP

        val keywords = rule.keywords.map(String::trim).filter(String::isNotEmpty)
        val matches = keywords.isNotEmpty() && when (rule.keywordMode) {
            KeywordMode.AND -> keywords.all { message.contains(it) }
            KeywordMode.OR -> keywords.any { message.contains(it) }
        }
        return if (matches || !rule.genericRuleEnabled) FilterDecision.ANALYZE else FilterDecision.GENERIC
    }
}
