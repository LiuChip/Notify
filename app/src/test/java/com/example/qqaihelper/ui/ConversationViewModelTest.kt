package com.example.qqaihelper.ui

import android.content.Context
import android.os.Looper
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import com.example.qqaihelper.ai.DecisionParseException
import com.example.qqaihelper.ai.LlmException
import com.example.qqaihelper.ai.LlmClient
import com.example.qqaihelper.ai.LlmMessage
import com.example.qqaihelper.data.ConversationStore
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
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
class ConversationViewModelTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private lateinit var store: ConversationStore
    private lateinit var viewModelStore: ViewModelStore
    private lateinit var viewModel: ConversationViewModel
    private lateinit var client: RecordingClient

    @Before fun setUp() {
        context.deleteDatabase("agent_conversations.db")
        store = ConversationStore(context)
        client = RecordingClient()
        viewModelStore = ViewModelStore()
        viewModel = ViewModelProvider(viewModelStore, object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : androidx.lifecycle.ViewModel> create(modelClass: Class<T>): T =
                ConversationViewModel(context.applicationContext as android.app.Application, store) { client } as T
        })[ConversationViewModel::class.java]
        awaitCondition { !viewModel.state.value.loading }
    }

    @After fun tearDown() {
        viewModelStore.clear()
        context.deleteDatabase("agent_conversations.db")
    }

    @Test fun blankMessageWithoutAttachmentIsIgnored() {
        assertFalse(viewModel.send("  "))
        assertTrue(viewModel.state.value.messages.isEmpty())
    }

    @Test fun scheduleFailuresExplainTheStageWithoutStoringPrivateErrorDetails() {
        val privateText = "private assistant output"
        listOf(
            DecisionParseException(privateText) to "格式",
            LlmException(privateText, kind = LlmException.Kind.CONFIGURATION) to "配置",
            LlmException(privateText, kind = LlmException.Kind.NETWORK) to "网络",
            LlmException(privateText, kind = LlmException.Kind.TIMEOUT) to "超时",
            LlmException(privateText, kind = LlmException.Kind.TIMEOUT, timeoutStage = LlmException.TimeoutStage.IDLE) to "后续内容",
            LlmException(privateText, kind = LlmException.Kind.TIMEOUT, timeoutStage = LlmException.TimeoutStage.TOTAL) to "总时间",
            LlmException(privateText, kind = LlmException.Kind.TIMEOUT, timeoutStage = LlmException.TimeoutStage.CONNECTION) to "连接",
            LlmException(privateText, kind = LlmException.Kind.LIMIT) to "大小限制",
            LlmException(privateText, httpCode = 401) to "HTTP 401",
            LlmException(privateText, httpCode = 404) to "HTTP 404",
            LlmException(privateText, httpCode = 503) to "HTTP 503",
        ).forEach { (failure, reason) ->
            val message = scheduleFailureMessage(failure)
            assertTrue(message.contains(reason))
            assertTrue(message.contains("未写入"))
            assertFalse(message.contains(privateText))
        }
        val uncertain = scheduleFailureMessage(IllegalStateException(privateText))
        assertFalse(uncertain.contains(privateText))
        assertFalse(uncertain.contains("未写入"))
    }

    @Test fun freeFormReplyMustNotSuggestItCanCallOrHasAttemptedTheScheduleAction() {
        assertTrue(viewModel.send("下周三下午两点和李医生复诊，提前半小时提醒我"))
        awaitCondition { !viewModel.state.value.sending && client.calls.size == 1 }

        val system = client.systemPrompts.single()
        assertTrue(system.contains("没有可用工具"))
        assertFalse(system.contains("create_schedule"))
        assertTrue(viewModel.state.value.messages.last().events.any { it.contains("未调用工具") })
    }

    @Test fun editingAndResendingUpdatesOneUserTurnInsteadOfAppendingADuplicate() {
        assertTrue(viewModel.send("Original question", ConversationViewModel.ConversationAttachment("notes.txt", "source note")))
        awaitCondition { !viewModel.state.value.sending && client.calls.size == 1 }
        val originalUser = viewModel.state.value.messages.single { it.role == ConversationStore.ROLE_USER }

        viewModel.editAndResend(originalUser.id, "Edited question")
        awaitCondition { !viewModel.state.value.sending && client.calls.size == 2 }

        val messages = viewModel.state.value.messages
        assertEquals(1, messages.count { it.role == ConversationStore.ROLE_USER })
        assertEquals(1, messages.count { it.role == ConversationStore.ROLE_ASSISTANT })
        assertEquals(originalUser.id, messages.single { it.role == ConversationStore.ROLE_USER }.id)
        val editedUser = messages.single { it.role == ConversationStore.ROLE_USER }
        assertEquals("Edited question", editedUser.content)
        assertEquals("notes.txt", editedUser.attachmentName)
        assertEquals("source note", editedUser.attachmentContent)
        assertEquals(
            listOf("user:Edited question\n\n[用户附加文件：notes.txt]\nsource note"),
            client.calls.last().map { "${it.role}:${it.content}" },
        )
        assertTrue(messages.last().events.any { it.startsWith("模型正在思考") })
        assertTrue(messages.last().events.any { it.startsWith("模型已开始回答") })
    }


    @Test fun clearingHistoryReplacesItWithOneEmptyConversation() {
        assertTrue(viewModel.send("History entry"))
        awaitCondition { !viewModel.state.value.sending && viewModel.state.value.messages.size == 2 }
        val previousSession = checkNotNull(viewModel.state.value.sessionId)

        viewModel.clearHistory()
        awaitCondition {
            !viewModel.state.value.loading && viewModel.state.value.sessionId != previousSession &&
                viewModel.state.value.messages.isEmpty()
        }

        assertEquals(1, viewModel.state.value.sessions.size)
        assertEquals(ConversationStore.DEFAULT_TITLE, viewModel.state.value.sessions.single().title)
        assertTrue(store.messages(checkNotNull(viewModel.state.value.sessionId)).isEmpty())
    }

    @Test fun deletingCurrentConversationSelectsAnotherOrCreatesAnEmptyOne() {
        assertTrue(viewModel.send("Entry to remove"))
        awaitCondition { !viewModel.state.value.sending && viewModel.state.value.messages.size == 2 }
        val session = checkNotNull(viewModel.state.value.sessionId)

        viewModel.deleteConversation(session)
        awaitCondition { !viewModel.state.value.loading && viewModel.state.value.sessionId != session }

        assertEquals(1, viewModel.state.value.sessions.size)
        assertTrue(viewModel.state.value.messages.isEmpty())
    }

    private fun awaitCondition(condition: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (!condition() && System.nanoTime() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(10)
        }
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue("Condition was not met before timeout", condition())
    }

    private class RecordingClient : LlmClient {
        val calls = mutableListOf<List<LlmMessage>>()
        val systemPrompts = mutableListOf<String>()

        override suspend fun complete(system: String, user: String, timeoutMs: Long): String = "answer"

        override suspend fun completeConversation(
            system: String,
            messages: List<LlmMessage>,
            timeoutMs: Long,
            onContent: (String) -> Unit,
            onThinking: () -> Unit,
        ): String {
            systemPrompts += system
            calls += messages
            onThinking()
            onContent("Answer")
            return "Answer"
        }
    }
}
