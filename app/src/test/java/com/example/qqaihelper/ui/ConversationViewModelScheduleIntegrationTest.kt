package com.example.qqaihelper.ui

import android.content.Context
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import com.example.qqaihelper.ai.AnalysisCoordinator
import com.example.qqaihelper.ai.ConversationScheduleAssistant
import com.example.qqaihelper.ai.LlmClient
import com.example.qqaihelper.ai.LlmException
import com.example.qqaihelper.ai.LlmMessage
import com.example.qqaihelper.ai.DecisionApplier
import com.example.qqaihelper.data.AppGraph
import com.example.qqaihelper.data.Clock
import com.example.qqaihelper.data.ConversationStore
import com.example.qqaihelper.data.ScheduleDbHelper
import java.time.Instant
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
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
        val assistant = ConversationScheduleAssistant(
            AnalysisCoordinator(graph.items, graph.profiles, client, clock),
            DecisionApplier(graph.items, graph.events, graph.drafts, graph.helper, clock),
            graph.items,
            clock,
        )
        viewModelStore = ViewModelStore()
        viewModel = ViewModelProvider(viewModelStore, object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : androidx.lifecycle.ViewModel> create(modelClass: Class<T>): T =
                ConversationViewModel(
                    context.applicationContext as android.app.Application,
                    store,
                    scheduleAssistant = assistant,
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

    @Test fun sendingMeetingInConversationWritesItAndShowsSuccess() {
        assertTrue(viewModel.send("12月16日晚上5点开会"))
        await { !viewModel.state.value.sending }

        val item = graph.items.search("开会").single()
        assertEquals(Instant.parse("2026-12-16T17:00:00Z").toEpochMilli(), com.example.qqaihelper.data.ScheduleTime.epoch(item.due))
        assertTrue(viewModel.state.value.messages.last().content.contains("已添加到日程"))
        assertTrue(viewModel.state.value.messages.last().events.any { it == "日程已写入应用" })
    }

    @Test fun scheduleActionCompletesWithoutAnUnnecessarySecondModelCall() {
        client.failFollowUp = true
        assertTrue(viewModel.send("12月16日晚上5点开会"))
        await { !viewModel.state.value.sending }

        assertEquals(1, graph.items.search("开会").size)
        assertEquals(0, client.conversationCalls)
        assertTrue(viewModel.state.value.messages.last().content.contains("已添加到日程"))
        assertTrue(viewModel.state.value.messages.last().events.any { it == "日程已写入应用" })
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
        var failFollowUp = false
        var conversationCalls = 0

        override suspend fun complete(system: String, user: String, timeoutMs: Long): String =
            """{"action":"create","confidence":0.98,"reason":"用户明确要求添加会议","target_event_id":null,"title":"开会","type":"schedule","content":null,"due_text":"2026-12-16T17:00:00.000Z","due_raw":"晚上5点"}"""

        override suspend fun completeConversation(
            system: String,
            messages: List<LlmMessage>,
            timeoutMs: Long,
            onContent: (String) -> Unit,
            onThinking: () -> Unit,
        ): String {
            conversationCalls++
            if (failFollowUp) throw LlmException("测试：不应发起后续对话请求")
            return "已按要求整理。"
        }
    }
}
