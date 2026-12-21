package com.example.qqaihelper.ai

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.qqaihelper.data.CaptureRule
import com.example.qqaihelper.data.CaptureRuleRepository
import com.example.qqaihelper.data.KeywordMode
import com.example.qqaihelper.data.RuleStats
import com.example.qqaihelper.data.RuleStatsRepository
import com.example.qqaihelper.data.ScheduleDbHelper
import com.example.qqaihelper.filter.BurstBatcher
import com.example.qqaihelper.filter.CapturedNotification
import com.example.qqaihelper.filter.GenericFilter
import com.example.qqaihelper.filter.NotificationBatchProcessor
import java.time.LocalDate
import java.util.UUID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test

class NotificationBurstDeviceTest {
    @Test fun sixtyNotificationsUseSixSeparateBatchesAndPersistStats() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val name = "burst-${UUID.randomUUID()}.db"
        val helper = ScheduleDbHelper(context, name)
        try {
            val day = LocalDate.of(2026, 12, 14)
            val rules = CaptureRuleRepository(context, helper)
            val stats = RuleStatsRepository(helper)
            val apps = listOf("qa.first", "qa.second")
            for (app in apps) rules.save(CaptureRule(app, true, emptyList(), KeywordMode.OR, true, "Keep interviews"))
            val batches = mutableListOf<String>()
            val kept = mutableListOf<String>()
            val client = object : LlmClient {
                override suspend fun complete(system: String, user: String, timeoutMs: Long): String {
                    val messages = JSONObject(user).getJSONArray("messages")
                    assertEquals(10, messages.length())
                    val app = messages.getJSONObject(0).getString("app_name")
                    batches += app
                    val results = JSONArray()
                    for (i in 9 downTo 0) {
                        val entry = messages.getJSONObject(i)
                        assertEquals(app, entry.getString("app_name"))
                        val keep = entry.getString("content").startsWith("interview")
                        results.put(JSONObject().put("i", i).put("keep", keep).put("reason", "fixture"))
                    }
                    return JSONObject().put("results", results).toString()
                }
            }
            val processor = NotificationBatchProcessor(GenericFilter(client))
            val done = CompletableDeferred<Unit>()
            val batcher = BurstBatcher<String, CapturedNotification>(this) { app, batch ->
                processor.process(rules.get(app), batch, { date, delta -> stats.record(app, date, delta) }, deliver = {
                    kept += it.message
                })
                if (batches.size == 6) done.complete(Unit)
            }
            try {
                repeat(60) { index ->
                    val app = apps[index % 2]
                    val kind = if (index % 4 < 2) "interview" else "sale"
                    batcher.enqueue(app, CapturedNotification(app, "recruiter", "$kind $index", day))
                }
                withTimeout(15_000) { done.await() }
                assertEquals(List(6) { apps[it % 2] }, batches)
                assertEquals((0..59).filter { it % 4 < 2 }.map { "interview $it" }.sorted(), kept.sorted())
                for (app in apps) assertEquals(RuleStats(genericJudged = 30, genericKept = 15), stats.lastSevenDays(app, day))
            } finally {
                batcher.job.cancelAndJoin()
            }
        } finally {
            helper.close()
            context.deleteDatabase(name)
        }
    }
}
