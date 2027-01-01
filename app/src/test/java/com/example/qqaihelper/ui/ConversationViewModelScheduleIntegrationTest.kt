package com.example.qqaihelper.ui

import android.content.Context
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import com.example.qqaihelper.agent.ToolDescription
import com.example.qqaihelper.agent.ChatCapability
import com.example.qqaihelper.agent.ChatToolPolicy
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
import com.example.qqaihelper.data.ScheduleTime
import com.example.qqaihelper.reminder.ReminderStore
import java.time.Instant
import java.util.concurrent.TimeUnit
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
                    applier = graph.decisionApplier, clock = clock, graph = graph,
                ) { client } as T
        })[ConversationViewModel::class.java]
        await { !viewModel.state.value.loading }
    }

    @After fun tearDown() {
        context.getSharedPreferences("chat_tools", 0).edit().clear().commit()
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
        val run = graph.agentRuns.listForSession(checkNotNull(viewModel.state.value.sessionId)).single()
        assertEquals(com.example.qqaihelper.agent.AgentRunStore.Status.SUCCEEDED, run.status)
        val journal = graph.agentTranscripts.list(run.id)
        assertTrue(journal.any { it.kind == com.example.qqaihelper.agent.AgentTranscriptStore.Kind.TOOL_CALL })
        assertTrue(journal.any { it.kind == com.example.qqaihelper.agent.AgentTranscriptStore.Kind.TOOL_RESULT })
        assertTrue(journal.any { it.kind == com.example.qqaihelper.agent.AgentTranscriptStore.Kind.RUN_COMPLETED })
        assertTrue(journal.none { it.summary.contains("本科生教评") })
        client.next = emptyList()
        send("谢谢")
        assertEquals(batch, client.calls.last().subList(1, 3))
        assertEquals(1, graph.items.queryEffective(now).size)
    }

    @Test fun reminderOnlyUpdateIsConfirmedAndReturnedToTheSameConversation() {
        val policy = ChatToolPolicy(context)
        for (group in listOf(ChatCapability.EDIT, ChatCapability.REMINDERS)) {
            policy.setEnabled(group, true)
            client.expectedTools += group.tools
        }
        shadowOf(org.robolectric.RuntimeEnvironment.getApplication())
            .grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS)
        client.next = listOf(ToolCall("meeting", "create_schedule",
            """{"title":"开会","start_date":"2099-12-20","start_time":"15:00"}"""))
        send("2099 年 12 月 20 日 15:00 开会")
        val meeting = graph.items.queryEffective(now).single()
        val db = graph.helper.writableDatabase
        val due = ScheduleTime.epoch(meeting.due)
        val oldId = ReminderStore.create(db, meeting.id, ReminderStore.Spec(
            ScheduleTime.iso(due - TimeUnit.MINUTES.toMillis(10)), "带材料"
        ))
        val newTime = ScheduleTime.iso(due - TimeUnit.MINUTES.toMillis(30))
        val args = JSONObject().put("item_id", meeting.id).put("reminder_id", oldId).put("reminder_at", newTime)
        client.next = listOf(ToolCall("replace", "update_schedule", args.toString()))
        client.answer = "提醒已改为 14:30"
        assertTrue(viewModel.send("只把开会前 14:50 的提醒改到 14:30"))
        await { viewModel.approval.value != null }
        val request = checkNotNull(viewModel.approval.value)
        assertTrue(request.summary.contains("14:50") && request.summary.contains("14:30"))
        assertEquals("scheduled", ReminderStore.get(db, oldId)?.status)
        request.decision.complete(true)
        await { !viewModel.state.value.sending }
        val receipt = JSONObject(client.calls.last().last().content)
        assertEquals(receipt.toString(), "scheduled", receipt.getString("status"))
        assertEquals(newTime, receipt.getString("trigger_at"))
        assertEquals("带材料", ReminderStore.get(db, receipt.getLong("reminder_id"))?.label)
        assertEquals("canceled", ReminderStore.get(db, oldId)?.status)
        assertEquals(meeting, graph.items.get(meeting.id))
        assertEquals(client.answer, store.messages(checkNotNull(viewModel.state.value.sessionId)).last().content)
    }

    @Test fun interruptedRunShowsRecoveryNoticeAndRequiresReviewBeforeAnotherTurn() {
        val session = store.createSession(now)
        store.addMessage(
            session.id, ConversationStore.ROLE_ASSISTANT, "工具执行状态尚未确认。",
            events = listOf("收到工具调用请求"), complete = false, now = now,
        )
        val runId = graph.agentRuns.start(session.id, now, "chat_message_id=1")
        graph.agentRuns.checkpoint(runId, com.example.qqaihelper.agent.AgentRunStore.Status.EXECUTING_TOOL, now + 1, "tool=create_schedule")
        assertEquals(1, graph.agentRuns.markInterrupted(now + 2))

        viewModel.selectConversation(session.id)
        await { viewModel.state.value.recoverableRun?.id == runId }
        assertTrue(viewModel.state.value.messages.last().content.contains("没有自动重放"))
        assertFalse(viewModel.send("再试一次"))

        viewModel.acknowledgeInterruptedRun(runId)
        await { viewModel.state.value.recoverableRun == null }
        assertEquals(com.example.qqaihelper.agent.AgentRunStore.Status.REVIEWED,
            graph.agentRuns.listForSession(session.id).single().status)
        client.next = emptyList()
        assertTrue(viewModel.send("继续对话"))
        await { !viewModel.state.value.sending }
    }

    @Test fun userCanDiscardInterruptedRunAndItsPrivateJournal() {
        val session = store.createSession(now)
        store.addMessage(session.id, ConversationStore.ROLE_ASSISTANT, "", complete = false, now = now)
        val runId = graph.agentRuns.start(session.id, now)
        graph.agentRuns.checkpoint(runId,
            com.example.qqaihelper.agent.AgentRunStore.Status.EXECUTING_TOOL, now + 1, "tool=create_schedule")
        graph.agentRuns.claimSideEffect(runId, "create_schedule:uncertain", now + 2)
        graph.agentTranscripts.append(runId, 1,
            com.example.qqaihelper.agent.AgentTranscriptStore.Kind.TOOL_CALL, "tool request", now = now + 2)
        assertEquals(1, graph.agentRuns.markInterrupted(now + 3))

        viewModel.selectConversation(session.id)
        await { viewModel.state.value.recoverableRun?.id == runId }
        viewModel.discardInterruptedRun(runId)
        await { viewModel.state.value.recoverableRun == null }

        assertTrue(graph.agentRuns.listForSession(session.id).isEmpty())
        assertTrue(graph.agentTranscripts.list(runId).isEmpty())
        assertEquals(0, graph.helper.readableDatabase.rawQuery(
            "SELECT 1 FROM agent_side_effect WHERE run_id = ?", arrayOf(runId),
        ).use { it.count })
        assertTrue(viewModel.state.value.messages.last().complete)
    }

    @Test fun availabilityProposalNeedsConfirmationEvenAfterAnInterveningMessage() {
        ChatToolPolicy(context).setEnabled(ChatCapability.AVAILABILITY, true)
        client.expectedTools += listOf("find_free_slots", "check_schedule_conflicts")
        val create = client.next
        client.next = listOf(ToolCall("slots", "find_free_slots",
            """{"start_date":"2026-12-16","end_date":"2026-12-16","duration_minutes":60}"""))
        client.answer = "请确认时间"
        send("明天哪里有空？")
        client.next = emptyList()
        send("再说一次")
        client.next = create
        send("那这个呢？")
        assertEquals("confirmation_required", JSONObject(client.calls.last().last().content).getString("status"))
        assertTrue(graph.items.queryEffective(now).isEmpty())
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

    @Test fun fileReadsAreFreshAfterConfirmedWriteAndRawResultsStayInCurrentTurn() {
        ChatToolPolicy(context).setEnabled(ChatCapability.FILES, true)
        client.expectedTools += listOf("list_files", "read_file", "write_file")
        val space = viewModel.workspace(checkNotNull(viewModel.state.value.sessionId))
        space.save("data.txt", "before-private".byteInputStream())
        try {
            val read = ToolCall("read1", "read_file", """{"name":"data.txt"}""")
            client.next = listOf(read, ToolCall("write", "write_file",
                """{"name":"data.txt","content":"after-private"}"""), read.copy(id = "read2"))
            client.answer = "已完成"
            assertTrue(viewModel.send("替换内容并重新读取"))
            await { viewModel.approval.value != null }
            assertEquals("before-private", space.text("data.txt"))
            checkNotNull(viewModel.approval.value).decision.complete(true)
            await { !viewModel.state.value.sending }
            val results = client.calls.last().filter { it.role == "tool" }
            assertEquals(listOf("read1", "write", "read2"), results.map { it.toolCallId })
            assertEquals("before-private", JSONObject(results.first().content).getString("text"))
            assertEquals("after-private", JSONObject(results.last().content).getString("text"))
            val raw = viewModel.state.value.messages.last().toolHistory
            assertTrue("-private" !in raw)
            assertEquals(setOf("ok", "written"), ToolHistory.statuses(raw))
            client.next = emptyList()
            send("谢谢")
            assertTrue(client.calls.last().none { it.role == "tool" || "-private" in it.content })
        } finally { space.clear() }
    }

    @Test fun stoppingWhileApprovalIsOpenNeverWritesTheFile() {
        ChatToolPolicy(context).setEnabled(ChatCapability.FILES, true)
        client.expectedTools += listOf("list_files", "read_file", "write_file")
        val space = viewModel.workspace(checkNotNull(viewModel.state.value.sessionId))
        try {
            client.next = listOf(ToolCall("write", "write_file", """{"name":"data.txt","content":"never"}"""))
            assertTrue(viewModel.send("写文件"))
            await { viewModel.approval.value != null }
            val previous = checkNotNull(viewModel.approval.value)
            viewModel.cancelGeneration()
            await { !viewModel.state.value.sending && viewModel.approval.value == null }
            previous.decision.complete(true)
            assertTrue(space.files().isEmpty())
        } finally { space.clear() }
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
        var expectedTools = listOf("create_schedule", "confirm_schedule_proposal")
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
            assertEquals(expectedTools, tools.map { it.name })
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
