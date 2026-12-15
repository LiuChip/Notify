package com.example.qqaihelper.ai

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.qqaihelper.data.Action
import com.example.qqaihelper.data.AnalysisRequest
import com.example.qqaihelper.data.AppGraph
import com.example.qqaihelper.data.Clock
import com.example.qqaihelper.data.InputSource
import com.example.qqaihelper.data.ItemType
import com.example.qqaihelper.data.ScheduleDbHelper
import com.example.qqaihelper.data.ScheduleTime
import java.time.Instant
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.json.JSONObject

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ConversationScheduleAssistantTest {
    private lateinit var context: Context
    private lateinit var graph: AppGraph
    private val now = Instant.parse("2026-12-15T09:00:00Z").toEpochMilli()
    private val clock = object : Clock { override fun now() = now }

    @Before fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        context.deleteDatabase(ScheduleDbHelper.DATABASE_NAME)
        graph = AppGraph(context, clock)
    }

    @After fun tearDown() {
        graph.close()
        context.deleteDatabase(ScheduleDbHelper.DATABASE_NAME)
    }

    @Test fun clearMeetingRequestUsesAnalysisAndWritesScheduleItem() = runBlocking {
        val due = Instant.parse("2026-12-16T17:00:00Z").toEpochMilli()
        val model = DecisionClient(decision(due, title = "开会"))
        val assistant = assistant(model)

        val result = assistant.handle("12月16日晚上5点开会") { model }

        assertTrue(result is ConversationScheduleResult.Added)
        val item = graph.items.search("开会").single()
        assertEquals(ItemType.SCHEDULE, item.type)
        assertEquals(ScheduleTime.iso(due), item.due)
        assertTrue(item.aiCreated)
        assertEquals(1, model.completeCalls)
    }

    @Test fun chineseNumeralHourInMeetingReachesAnalysis() = runBlocking {
        val due = Instant.parse("2026-12-16T09:00:00Z").toEpochMilli()
        val model = DecisionClient(decision(due, title = "开会"))
        val result = assistant(model).handle("明天下午五点开会") { model }
        assertTrue(result is ConversationScheduleResult.Added)
        assertEquals(ScheduleTime.iso(due), graph.items.search("开会").single().due)
    }

    @Test fun incidentalDateOrActivityAloneDoesNotCaptureOrdinaryConversation() = runBlocking {
        val model = DecisionClient(decision(null, title = null, action = Action.IGNORE))
        val assistant = assistant(model)
        assertNull(assistant.handle("今天天气不错") { model })
        assertNull(assistant.handle("我们讨论一下代码风格") { model })
        assertEquals(0, model.completeCalls)
    }

    @Test fun malformedDecisionCannotCreateAnItemOrDraft() = runBlocking {
        val model = DecisionClient("已添加：开会")
        val failure = runCatching { assistant(model).handle("明天17:00开会") { model } }.exceptionOrNull()
        assertTrue(failure is DecisionParseException)
        assertTrue(graph.items.queryEffective(now).isEmpty())
        assertTrue(graph.drafts.listPending().isEmpty())
    }

    @Test fun explicitTimeThatCannotBeResolvedAsksInsteadOfInventingAndWriting() = runBlocking {
        val model = DecisionClient(decision(null, title = "开会"))
        val assistant = assistant(model)

        val result = assistant.handle("12月16日下午5点开会") { model }

        assertTrue(result is ConversationScheduleResult.NeedsClarification)
        assertTrue(graph.items.search("开会").isEmpty())
        assertTrue(graph.drafts.listPending().isEmpty())
    }

    @Test fun pastExplicitMeetingAsksForDateConfirmationAndWritesNothing() = runBlocking {
        val past = Instant.parse("2026-12-14T09:00:00Z").toEpochMilli()
        val model = DecisionClient(decision(past, title = "开会"))
        val assistant = assistant(model)

        val result = assistant.handle("12月14日晚上5点开会") { model }

        assertTrue(result is ConversationScheduleResult.NeedsClarification)
        assertTrue(graph.items.search("开会").isEmpty())
    }

    @Test fun yesterdayWithoutYearIsNotSilentlyMovedToNextYear() = runBlocking {
        val nextYear = Instant.parse("2027-12-14T09:00:00Z").toEpochMilli()
        val model = DecisionClient(decision(nextYear, title = "开会"))
        val result = assistant(model).handle("12月14日晚上5点开会") { model }

        assertTrue(result is ConversationScheduleResult.NeedsClarification)
        assertTrue(graph.items.search("开会").isEmpty())
        assertTrue(graph.drafts.listPending().isEmpty())
    }

    @Test fun unrelatedChatFallsThroughWithoutCallingScheduleAnalyzer() = runBlocking {
        val model = DecisionClient(decision(null, title = null, action = Action.IGNORE))
        val assistant = assistant(model)

        assertNull(assistant.handle("你能解释一下什么是 Agent 吗？") { model })
        assertEquals(0, model.completeCalls)
    }


    @Test fun timeWithoutDateNeverGuessesTodayOrAnotherDay() = runBlocking {
        val model = DecisionClient(decision(null, title = "开会"))
        val result = assistant(model).handle("下午5点开会") { model }

        assertTrue(result is ConversationScheduleResult.NeedsClarification)
        assertEquals(0, model.completeCalls)
        assertTrue(graph.items.search("开会").isEmpty())
    }

    @Test fun meetingDateWithoutStartTimeRequestsTheMissingTime() = runBlocking {
        val model = DecisionClient(decision(null, title = "开会"))
        val result = assistant(model).handle("12月16日开会") { model }

        assertTrue(result is ConversationScheduleResult.NeedsClarification)
        assertEquals(0, model.completeCalls)
        assertTrue(graph.items.search("开会").isEmpty())
    }

    @Test fun exampleAndQuestionAboutMeetingDoNotCreateSchedule() = runBlocking {
        val model = DecisionClient(decision(null, title = "开会"))
        val assistant = assistant(model)

        assertNull(assistant.handle("例如：12月16日晚上5点开会") { model })
        assertNull(assistant.handle("12月16日晚上5点开会吗？") { model })
        assertEquals(0, model.completeCalls)
        assertTrue(graph.items.search("开会").isEmpty())
    }

    private fun assistant(model: LlmClient) = ConversationScheduleAssistant(
        AnalysisCoordinator(graph.items, graph.profiles, model, clock),
        DecisionApplier(graph.items, graph.events, graph.drafts, graph.helper, clock),
        graph.items,
        clock,
    )

    private fun decision(due: Long?, title: String?, action: Action = Action.CREATE): String = JSONObject()
        .put("action", action.name.lowercase())
        .put("confidence", 0.98)
        .put("reason", "用户明确要求添加会议")
        .put("target_event_id", JSONObject.NULL)
        .put("title", title?.let { "\"$it\"" }?.let { org.json.JSONTokener(it).nextValue() } ?: JSONObject.NULL)
        .put("type", if (action == Action.IGNORE) JSONObject.NULL else "schedule")
        .put("content", JSONObject.NULL)
        .put("due_text", due?.let(ScheduleTime::iso) ?: JSONObject.NULL)
        .put("due_raw", if (due == null) "晚上5点" else "晚上5点")
        .toString()

    private class DecisionClient(private val response: String) : LlmClient {
        var completeCalls = 0
        override suspend fun complete(system: String, user: String, timeoutMs: Long): String {
            completeCalls++
            assertTrue(system.contains("日程"))
            assertTrue(user.contains("【当前时间与时区】"))
            return response
        }
        override suspend fun completeConversation(
            system: String,
            messages: List<LlmMessage>,
            timeoutMs: Long,
            onContent: (String) -> Unit,
            onThinking: () -> Unit,
        ): String = error("Schedule requests use the structured schedule analysis tool")
    }
}
