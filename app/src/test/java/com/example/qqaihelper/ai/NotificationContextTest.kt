package com.example.qqaihelper.ai

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.qqaihelper.data.AnalysisRequest
import com.example.qqaihelper.data.AppGraph
import com.example.qqaihelper.data.Clock
import com.example.qqaihelper.data.InputSource
import com.example.qqaihelper.data.NotificationProcessingStore
import com.example.qqaihelper.data.ScheduleDbHelper
import com.example.qqaihelper.data.ScheduleTime
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.Job
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class NotificationContextTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private var now = 1_800_000_000_000L
    private val clock = object : Clock {
        override fun now() = this@NotificationContextTest.now
    }
    private lateinit var graph: AppGraph

    @Before fun setUp() {
        context.deleteDatabase(ScheduleDbHelper.DATABASE_NAME)
        graph = AppGraph(context, clock)
    }

    @After fun tearDown() {
        com.example.qqaihelper.HomeActivity.resetGraphForTests()
        graph.close()
        context.deleteDatabase(ScheduleDbHelper.DATABASE_NAME)
    }

    @Test fun modelLatencyAloneCommitsOnceUsingTheWriteTime() {
        val fact = graph.profiles.insert("Stable preference", 0.8, null, null, now)
        var calls = 0
        val ids = analyze(rawContent = "Stable preference") { prompt ->
            calls++
            assertTrue(prompt.contains("【当前时间与时区】"))
            assertTrue(prompt.contains("Stable preference"))
            now += 5_000
            graph.profiles.markUsed(fact, now)
            create("Result")
        }
        assertEquals(1, calls)
        val item = checkNotNull(graph.items.get(ids.single()))
        assertEquals("Result", item.title)
        assertEquals(ScheduleTime.iso(now), item.createdAt)
        assertTrue(graph.drafts.listPending().isEmpty())
    }

    @Test fun crossingAnExistingDeadlineReplansWithTheNewEffectiveSet() {
        analyze { create("Expiring", now + 1_000) }
        var calls = 0
        val ids = analyze { prompt ->
            now += 2_000
            if (++calls == 1) {
                assertTrue(prompt.contains("Expiring"))
                create("Stale")
            } else {
                assertFalse(prompt.contains("Expiring"))
                create("Fresh")
            }
        }
        assertEquals(2, calls)
        assertEquals("Fresh", graph.items.get(ids.single())?.title)
        assertTrue(graph.items.search("Stale").isEmpty())
    }

    @Test fun newDeadlineAlreadyPastAtCommitCannotBeWritten() {
        var calls = 0
        val ids = analyze {
            calls++
            val deadline = now + 1_000
            now += 2_000
            create("Too late", deadline)
        }
        assertEquals(1, calls)
        assertTrue(ids.isEmpty())
        assertTrue(graph.items.search("").isEmpty())
        assertTrue(graph.drafts.listPending().isEmpty())
    }

    @Test fun overdueTaskRemainsInContextButCrossingItsDeadlineReplansOnce() {
        val due = now + 1_000
        val task = analyze { create("Submit", due, "task") }.single()
        var calls = 0
        val ids = analyze { prompt ->
            assertTrue(prompt.contains("Submit"))
            now += 2_000
            if (++calls == 1) {
                assertFalse(prompt.contains("\"overdue\":true"))
                create("Stale")
            } else {
                assertTrue(prompt.contains("\"overdue\":true"))
                // An elapsed task deadline should not block a meeting in the next hour.
                create("Fresh", now + 60_000)
            }
        }
        assertEquals(2, calls)
        assertEquals("Fresh", graph.items.get(ids.single())?.title)
        assertEquals(listOf(task, ids.single()), graph.items.queryEffective(now).map { it.id })
    }

    @Test fun profileChangesOnBothAttemptsLeaveOnlyAnUntargetedDraft() {
        var calls = 0
        val ids = analyze(rawContent = "仅限学生") {
            now += 100
            graph.profiles.insert("New fact ${++calls}", 0.8, null, null, now, category = "identity")
            """{"action":"update","target_event_id":42,"title":"Stale","confidence":0.9,"reason":"test"}"""
        }
        assertEquals(2, calls)
        assertTrue(ids.isEmpty())
        assertTrue(graph.items.search("").isEmpty())
        val draft = graph.drafts.listPending().single()
        assertTrue(JSONObject(draft.proposedJson).isNull("target_event_id"))
        assertTrue(draft.reason.contains("重新确认"))
    }

    @Test fun notificationContextIncludesRelevantProfileFieldsAndRequestsUncertaintyInsteadOfGuessing() = runBlocking<Unit> {
        graph.profiles.insert(
            "Graduate student", 1.0, "user-confirmed", null, now,
            category = "identity", profileKey = "student_status", description = "Enrolled this term"
        )
        graph.profiles.insert(
            "Prefers reminders one day early", 1.0, "user-confirmed", null, now,
            category = "reminder_preferences", profileKey = "advance_notice"
        )
        val client = object : LlmClient {
            override suspend fun complete(system: String, user: String, timeoutMs: Long): String {
                assertTrue(system.contains("无法确定适用对象时不得自行假定"))
                assertTrue(user.contains("\"category\":\"identity\""))
                assertTrue(user.contains("\"key\":\"student_status\""))
                assertTrue(user.contains("Graduate student"))
                assertFalse(user.contains("Prefers reminders one day early"))
                return create("Synthetic registration notice")
            }
        }
        graph.analyzeNotification(
            AnalysisRequest(InputSource.NOTIFICATION, "仅限已报名学生参加", "test.app", null, null),
            AnalysisCoordinator(graph.items, graph.profiles, client, clock)
        )
    }

    @Test fun notificationJournalCommitsItemIdsWithTheDecisionTransaction() = runBlocking {
        val request = AnalysisRequest(InputSource.NOTIFICATION, "Synthetic durable notice", "test.app", "sender", null)
        val client = object : LlmClient {
            override suspend fun complete(system: String, user: String, timeoutMs: Long) = create("Journaled")
        }
        val owner = Job()
        try {
            val ids = graph.enqueueNotification(
                request, owner,
                AnalysisCoordinator(graph.items, graph.profiles, client, clock)
            ).await()
            val record = graph.notificationProcessing.listRecent().single()
            assertEquals(1, ids.size)
            assertEquals(NotificationProcessingStore.Status.SUCCEEDED, record.status)
            assertEquals(ids, record.itemIds)
            assertEquals("Journaled", graph.items.get(ids.single())?.title)
        } finally {
            owner.cancel()
        }
    }

    private fun analyze(rawContent: String = "Synthetic", reply: (String) -> String): List<Long> = runBlocking {
        val client = object : LlmClient {
            override suspend fun complete(system: String, user: String, timeoutMs: Long) = reply(user)
        }
        graph.analyzeNotification(
            AnalysisRequest(InputSource.NOTIFICATION, rawContent, "test.app", null, null),
            AnalysisCoordinator(graph.items, graph.profiles, client, clock)
        )
    }

    private fun create(title: String, deadline: Long? = null, type: String = "schedule") = JSONObject()
        .put("action", "create").put("title", title).put("type", type)
        .put("confidence", 0.9).put("reason", "test")
        .put("due_text", deadline?.let(ScheduleTime::iso)).toString()
}
