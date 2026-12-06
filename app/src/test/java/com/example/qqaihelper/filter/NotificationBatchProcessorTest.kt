package com.example.qqaihelper.filter

import com.example.qqaihelper.ai.LlmClient
import com.example.qqaihelper.data.CaptureRule
import com.example.qqaihelper.data.KeywordMode
import com.example.qqaihelper.data.RuleStats
import java.time.LocalDate
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class NotificationBatchProcessorTest {
    @Test fun queuedMessagesUseCurrentRuleAndOnlyDeliverKeptEntries() = runBlocking {
        val day = LocalDate.of(2026, 12, 6)
        val inputs = listOf("confirmed meeting", "sale", "interview").map {
            CapturedNotification("Chat", "Sender", it, day)
        }
        val delivered = mutableListOf<CapturedNotification>()
        val recorded = mutableListOf<Pair<LocalDate, RuleStats>>()
        val filter = GenericFilter(object : LlmClient {
            override suspend fun complete(system: String, user: String, timeoutMs: Long): String {
                val messages = JSONObject(user).getJSONArray("messages")
                assertEquals(2, messages.length())
                assertEquals("sale", messages.getJSONObject(0).getString("text"))
                assertEquals("interview", messages.getJSONObject(1).getString("text"))
                return """{"results":[{"i":1,"keep":true,"reason":"interview"},{"i":0,"keep":false,"reason":"promotion"}]}"""
            }
        })
        val rule = CaptureRule("example.chat", true, listOf("meeting"), KeywordMode.OR, true, "Keep appointments")
        val processor = NotificationBatchProcessor(filter)
        processor.process(rule, inputs, { date, delta -> recorded.add(date to delta) }, { delivered.add(it) })
        assertEquals(listOf(inputs[0], inputs[2]), delivered)
        assertEquals(listOf(
            day to RuleStats(keywordHit = 1),
            day to RuleStats(genericJudged = 1),
            day to RuleStats(genericJudged = 1, genericKept = 1)
        ), recorded)
    }
}
