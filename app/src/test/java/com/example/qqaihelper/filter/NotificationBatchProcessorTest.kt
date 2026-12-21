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
        val inputs = listOf("confirmed meeting", "sale", "interview").mapIndexed { index, text ->
            CapturedNotification("Chat", "Sender $index", text, day)
        }
        val template = "Check {{app_name}} / {{sender}} / {{content}}"
        var calls = 0
        val delivered = mutableListOf<CapturedNotification>()
        val ignored = mutableListOf<Pair<CapturedNotification, String>>()
        val recorded = mutableListOf<Pair<LocalDate, RuleStats>>()
        val filter = GenericFilter(object : LlmClient {
            override suspend fun complete(system: String, user: String, timeoutMs: Long): String {
                calls++
                val body = JSONObject(user)
                assertEquals(template, body.getString("rule"))
                val messages = body.getJSONArray("messages")
                assertEquals(2, messages.length())
                inputs.drop(1).forEachIndexed { index, entry ->
                    val row = messages.getJSONObject(index)
                    assertEquals(index, row.getInt("i"))
                    assertEquals(entry.app, row.getString("app_name"))
                    assertEquals(entry.sender, row.getString("sender"))
                    assertEquals(entry.message, row.getString("content"))
                }
                org.junit.Assert.assertTrue(system.contains("bind {{app_name}}, {{sender}}, and {{content}}"))
                return """{"results":[{"i":1,"keep":true,"reason":"interview"},{"i":0,"keep":false,"reason":"promotion"}]}"""
            }
        })
        val rule = CaptureRule("example.chat", true, listOf("meeting"), KeywordMode.OR, true, template)
        val processor = NotificationBatchProcessor(filter)
        processor.process(
            rule, inputs,
            { date, delta -> recorded.add(date to delta) },
            { delivered.add(it) },
            { entry, reason -> ignored.add(entry to reason) }
        )
        assertEquals(1, calls)
        assertEquals(listOf(inputs[0], inputs[2]), delivered)
        assertEquals(listOf(inputs[1] to "GenericFilter"), ignored)
        assertEquals(listOf(
            day to RuleStats(keywordHit = 1),
            day to RuleStats(genericJudged = 1),
            day to RuleStats(genericJudged = 1, genericKept = 1)
        ), recorded)
    }
}
