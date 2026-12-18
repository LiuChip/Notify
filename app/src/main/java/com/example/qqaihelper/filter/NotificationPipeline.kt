package com.example.qqaihelper.filter

import com.example.qqaihelper.data.CaptureRule
import com.example.qqaihelper.data.KeywordMode

internal enum class FilterDecision { DROP, ANALYZE, GENERIC }

internal object NotificationPipeline {
    fun route(rule: CaptureRule?, message: String): FilterDecision {
        if (rule == null || !rule.enabled) return FilterDecision.DROP

        return if (matchesKeywords(rule, message) || !rule.genericRuleEnabled) {
            FilterDecision.ANALYZE
        } else {
            FilterDecision.GENERIC
        }
    }

    fun matchesKeywords(rule: CaptureRule, message: String): Boolean {
        val keywords = rule.keywords.map(String::trim).filter(String::isNotEmpty)
        return keywords.isNotEmpty() && when (rule.keywordMode) {
            KeywordMode.AND -> keywords.all { message.contains(it) }
            KeywordMode.OR -> keywords.any { message.contains(it) }
        }
    }
}
