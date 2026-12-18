package com.example.qqaihelper.filter

import com.example.qqaihelper.data.CaptureRule
import com.example.qqaihelper.data.KeywordMode
import org.junit.Assert.assertEquals
import org.junit.Test

class NotificationPipelineTest {
    private val rule = CaptureRule("example.chat", true, listOf("interview", "tomorrow"), KeywordMode.OR, true, "Keep useful messages")

    @Test fun unknownAndDisabledRulesDropNotifications() {
        assertEquals(FilterDecision.DROP, NotificationPipeline.route(null, "interview"))
        assertEquals(FilterDecision.DROP, NotificationPipeline.route(rule.copy(enabled = false), "interview"))
    }

    @Test fun keywordHitsGoDirectlyToAnalysis() {
        assertEquals(FilterDecision.ANALYZE, NotificationPipeline.route(rule, "interview"))
        assertEquals(FilterDecision.ANALYZE, NotificationPipeline.route(rule.copy(keywordMode = KeywordMode.AND), "interview tomorrow"))
    }

    @Test fun incompleteAndEmptyKeywordListsUseGenericFiltering() {
        assertEquals(FilterDecision.GENERIC, NotificationPipeline.route(rule.copy(keywordMode = KeywordMode.AND), "interview"))
        assertEquals(FilterDecision.GENERIC, NotificationPipeline.route(rule.copy(keywords = emptyList(), keywordMode = KeywordMode.AND), "interview"))
    }

    @Test fun keywordMissWithGenericDisabledStillGoesToAnalysis() {
        assertEquals(FilterDecision.ANALYZE, NotificationPipeline.route(rule.copy(genericRuleEnabled = false), "hello"))
    }
}
