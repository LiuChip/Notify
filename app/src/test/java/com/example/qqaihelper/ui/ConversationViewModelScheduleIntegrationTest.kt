package com.example.qqaihelper.ui

import android.content.Context
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import com.example.qqaihelper.agent.ToolDescription
import com.example.qqaihelper.ai.ToolCall
import com.example.qqaihelper.ai.ToolHistory
import org.json.JSONObject
import kotlinx.coroutines.awaitCancellation
import com.example.qqaihelper.ai.LlmClient
import com.example.qqaihelper.ai.LlmException
import com.example.qqaihelper.ai.LlmMessage
import com.example.qqaihelper.data.AppGraph
import com.example.qqaihelper.data.Clock
import com.example.qqaihelper.data.ConversationStore
import com.example.qqaihelper.data.ScheduleDbHelper
import java.time.Instant
import java.util.concurrent.TimeUnit
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ConversationViewModelScheduleIntegrationTest {
    private lateinit var context: Context
    private lateinit var graph: AppGraph
    private lateinit var store: ConversationStore
    private lateinit var viewModelStore: ViewModelStore
    private lateinit var viewModel: ConversationViewModel
    private lateinit var client: ScheduleClient
    private val now = Instant.parse("2026-12-15T09:00:00Z").toEpochMilli()
    private val clock = object : Clock { override fun now() = now }

    @Before fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        context.deleteDatabase(ScheduleDbHelper.DATABASE_NAME)
        context.deleteDatabase("agent_conversations.db")
        graph = AppGraph(context, clock)
        store = ConversationStore(context)
        client = ScheduleClient()
        viewModelStore = ViewModelStore()
        viewModel = ViewModelProvider(viewModelStore, object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : androidx.lifecycle.ViewModel> create(modelClass: Class<T>): T =
                ConversationViewModel(
                    context.applicationContext as android.app.Application,
                    store,
                    applier = graph.decisionApplier, clock = clock,
                ) { client } as T
        })[ConversationViewModel::class.java]
        await { !viewModel.state.value.loading }
    }

    @After fun tearDown() {
        viewModelStore.clear()
        graph.close()
        store.close()
        context.deleteDatabase(ScheduleDbHelper.DATABASE_NAME)
        context.deleteDatabase("agent_conversations.db")
    }

    private fun send(text: String) {
        assertTrue(viewModel.send(text))
        await { !viewModel.state.value.sending }
    }

    @Test fun originalNoticeCreatesOneWindowAndReplaysRealToolHistoryOnNextQuestion() {
        send("12 月 14 日本科生教评开启，12 月 31 日结束。")
        assertEquals(1, graph.items.queryEffective(now).size)
        assertEquals(2, client.calls.size)
        val batch = client.calls.last().drop(1)
        assertEquals(listOf("assistant", "tool"), batch.map { it.role })
        assertEquals("c1", batch.first().toolCalls.single().id)
        assertEquals("c1", batch.last().toolCallId)
        assertEquals("created", JSONObject(batch.last().content).getString("status"))
        val saved = store.messages(checkNotNull(viewModel.state.value.sessionId)).last()
        assertEquals(batch, ToolHistory.decode(saved.toolHistory))
        assertTrue(saved.events.any { it.contains("create_schedule") })
        assertTrue(saved.events.any { it.contains("2026-12-14 至 2026-12-31") })
        assertEquals("教评已经保存", saved.content)
        client.next = emptyList()
        send("谢谢")
        assertEquals(batch, client.calls.last().subList(1, 3))
        assertEquals(1, graph.items.queryEffective(now).size)
    }

    @Test fun modelDecidesEvenWhenThereIsNoLocalDateOrActivityKeyword() {
        send("就按刚才说的办")
        assertEquals(1, graph.items.queryEffective(now).size)
    }

    @Test fun explicitDateAndTextOnlyAnswerNeverWriteEvenIfTextLooksLikeACall() {
        client.next = emptyList()
        client.answer = """{"name":"create_schedule","arguments":{}}"""
        send("12月16日晚上5点开会")
        assertEquals(1, client.calls.size)
        assertTrue(graph.items.queryEffective(now).isEmpty())
        assertTrue(viewModel.state.value.messages.last().events.any { it.contains("未调用工具") })
    }

    @Test fun failedFollowUpPreservesActualReceipt() {
        client.failFollowUp = true
        send("添加")
        assertEquals(2, client.calls.size)
        assertEquals(1, graph.items.queryEffective(now).size)
        assertTrue(viewModel.state.value.messages.last().content.contains("已添加到日程"))
    }

    @Test fun cancellingWhileWaitingForFinalAnswerPreservesReceiptAndBatch() {
        client.holdFollowUp = true
        assertTrue(viewModel.send("添加"))
        await { client.calls.size == 2 }
        viewModel.cancelGeneration()
        await { !viewModel.state.value.sending }
        val reply = viewModel.state.value.messages.last()
        assertTrue(reply.content.contains("已添加到日程"))
        assertEquals(2, ToolHistory.decode(reply.toolHistory).size)
        assertEquals(1, graph.items.queryEffective(now).size)
    }

    @Test fun unknownAndMalformedCallsAreReturnedAsErrorsAndRepeatedWritesAreIdempotent() {
        val original = client.next.single()
        client.next = listOf(original.copy(id = "a", name = "commit_transaction"),
            original.copy(id = "b", arguments = original.arguments + " trailing"),
            original, original.copy(id = "c2"))
        send("处理")
        val results = client.calls.last().filter { it.role == "tool" }.map { JSONObject(it.content) }
        assertEquals(listOf("unknown_tool", "invalid_arguments", "created", "created"), results.map { it.getString("status") })
        assertTrue(results.last().getBoolean("replayed"))
        assertEquals(1, graph.items.queryEffective(now).size)
    }

    @Test fun oversizedBatchDoesNotPartiallyExecute() {
        client.next = List(9) { client.next.single().copy(id = "id$it") }
        send("处理")
        assertEquals(1, client.calls.size)
        assertTrue(graph.items.queryEffective(now).isEmpty())
    }

    @Test fun repeatedCallsWithFreshIdsStopWithinRoundBudget() {
        client.repeatCall = true
        client.uniqueIds = true
        send("处理")
        assertEquals(5, client.calls.size)
        assertEquals(1, graph.items.queryEffective(now).size)
        assertEquals(8, ToolHistory.decode(viewModel.state.value.messages.last().toolHistory).size)
    }

    @Test fun repeatedCallIdStopsLoopWithoutReplayingCommittedWork() {
        client.repeatCall = true
        send("试试")
        assertEquals(2, client.calls.size)
        assertEquals(1, graph.items.queryEffective(now).size)
        assertTrue(viewModel.state.value.messages.last().content.contains("已添加到日程"))
    }

    private fun await(condition: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (!condition() && System.nanoTime() < deadline) {
            shadowOf(android.os.Looper.getMainLooper()).idle()
            Thread.sleep(10)
        }
        shadowOf(android.os.Looper.getMainLooper()).idle()
        assertTrue("Condition was not met before timeout", condition())
    }

    private class ScheduleClient : LlmClient {
        val calls = java.util.concurrent.CopyOnWriteArrayList<List<LlmMessage>>()
        var failFollowUp = false
        var holdFollowUp = false
        var repeatCall = false
        var uniqueIds = false
        var answer = "教评已经保存"
        var next = listOf(ToolCall("c1", "create_schedule",
            """{"title":"本科生教评","start_date":"2026-12-14","end_date":"2026-12-31"}"""))

        override suspend fun complete(system: String, user: String, timeoutMs: Long): String = error("No intent preflight")

        override suspend fun completeAgent(
            system: String, messages: List<LlmMessage>, tools: List<ToolDescription>, timeoutMs: Long,
            onContent: (String) -> Unit, onThinking: () -> Unit,
        ): LlmMessage {
            assertEquals(listOf("create_schedule"), tools.map { it.name })
            assertTrue(system.contains("时区：") && system.contains("已过日期顺延到明年"))
            calls.add(messages)
            if (messages.last().role == "tool") {
                if (failFollowUp) throw LlmException("private error")
                if (holdFollowUp) awaitCancellation()
                if (!repeatCall) return LlmMessage("assistant", answer)
            }
            if (uniqueIds) next = next.map { it.copy(id = "call_${calls.size}") }
            return if (next.isEmpty()) LlmMessage("assistant", answer) else LlmMessage("assistant", "", next)
        }
    }
}
