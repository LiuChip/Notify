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
        context.getSharedPreferences(com.example.qqaihelper.AiOptionsActivity.PREFS_NAME, 0).edit().clear().commit()
        context.deleteDatabase("agent_conversations.db")
        context.filesDir.resolve("attachments").deleteRecursively()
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
        context.getSharedPreferences(com.example.qqaihelper.AiOptionsActivity.PREFS_NAME, 0).edit().clear().commit()
        viewModelStore.clear()
        context.deleteDatabase("agent_conversations.db")
    }

    @Test fun blankMessageWithoutAttachmentIsIgnored() {
        assertFalse(viewModel.send("  "))
        assertTrue(viewModel.state.value.messages.isEmpty())
    }

    @Test fun failedReplyInsertPreservesExactDraftAndRollsBackUserMessage() {
        val session = checkNotNull(viewModel.state.value.sessionId)
        val drafts = ConversationDrafts(context)
        val text = "  私人草稿\n第二行  "
        drafts.save(session, text)
        context.openOrCreateDatabase("agent_conversations.db", 0, null).use { db ->
            db.execSQL("""CREATE TRIGGER fail_reply BEFORE INSERT ON chat_message
                WHEN NEW.role='assistant' BEGIN SELECT RAISE(ABORT, 'test failure'); END""")
            assertTrue(viewModel.send(text))
            awaitCondition { !viewModel.state.value.sending }
            assertEquals(text, drafts.read(session))
            assertTrue(store.messages(session).isEmpty())
            assertTrue(client.calls.isEmpty())
            assertEquals(context.getString(com.example.qqaihelper.R.string.chat_storage_failure), viewModel.state.value.error)
            db.execSQL("DROP TRIGGER fail_reply")
        }
        assertTrue(viewModel.send(text))
        awaitCondition { !viewModel.state.value.sending }
        assertEquals("", drafts.read(session))
        assertEquals(text.trim(), client.calls.single().single().content)
    }

    @Test fun committingAPreviousTurnDoesNotEraseNewerInput() {
        val session = checkNotNull(viewModel.state.value.sessionId)
        val drafts = ConversationDrafts(context)
        drafts.save(session, "first")
        assertTrue(viewModel.send("first"))
        drafts.save(session, "incoming share")
        awaitCondition { !viewModel.state.value.sending }
        assertEquals("incoming share", drafts.read(session))
        assertEquals("first", client.calls.single().single().content)
    }

    @Test fun stoppingImmediatelyAfterEditingLeavesTheCommittedHistoryVisible() {
        assertTrue(viewModel.send("first"))
        awaitCondition { !viewModel.state.value.sending }
        val state = viewModel.state.value
        val session = checkNotNull(state.sessionId)
        val id = state.messages.first().id
        viewModel.editAndResend(id, "edited")
        viewModel.cancelGeneration()
        awaitCondition { !viewModel.state.value.sending }
        val stored = store.messages(session)
        assertEquals("edited", stored.single().content)
        assertEquals(stored, viewModel.state.value.messages)
        assertEquals(1, client.calls.size)
    }

    @Test fun scheduleFailuresExplainTheStageWithoutStoringPrivateErrorDetails() {
        val privateText = "private assistant output"
        listOf(
            DecisionParseException(privateText) to "格式",
            LlmException(privateText, kind = LlmException.Kind.CONFIGURATION) to "配置",
            LlmException(privateText, kind = LlmException.Kind.CAPABILITY,
                unsupported = LlmException.Unsupported.TOOLS) to "工具调用",
            LlmException(privateText, kind = LlmException.Kind.CAPABILITY,
                unsupported = LlmException.Unsupported.DIALECT) to "协议",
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

    @Test fun sharedAgentPromptDocumentsReminderToolsAndRequiresExplicitUserTiming() {
        val prompt = ConversationViewModel.SYSTEM_PROMPT
        assertTrue(prompt.contains("list_reminders"))
        assertTrue(prompt.contains("create_reminder"))
        assertTrue(prompt.contains("cancel_reminder"))
        assertTrue(prompt.contains("明确提醒时间"))
        assertTrue(prompt.contains("逐项确认"))
        assertFalse(prompt.contains("不能设置提醒"))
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

    @Test fun unconfiguredProviderLeavesSharedAttachmentsInComposerWithoutModelCall() {
        val uri = android.net.Uri.parse("content://samples/provider-disabled")
        shadowOf(context.contentResolver).registerInputStream(uri, "private".byteInputStream())
        viewModel.attach(listOf(uri))
        awaitCondition { !viewModel.state.value.importing }
        assertFalse(viewModel.send("review", attachments = viewModel.state.value.pendingFiles))
        assertTrue(client.calls.isEmpty())
        assertEquals(1, viewModel.state.value.pendingFiles.size)
        assertEquals(context.getString(com.example.qqaihelper.R.string.chat_service_file), viewModel.state.value.error)
    }

    @Test fun followUpTurnKeepsPreviouslySentAttachmentBoundToItsUserMessage() {
        context.getSharedPreferences(com.example.qqaihelper.AiOptionsActivity.PREFS_NAME, 0).edit()
            .putString(com.example.qqaihelper.AiOptionsActivity.KEY_API_URL, "https://provider.example/v1")
            .putString(com.example.qqaihelper.AiOptionsActivity.KEY_MODEL_NAME, "model")
            .putString(com.example.qqaihelper.ai.ModelCredentials.IDENTITY, "test").commit()
        com.example.qqaihelper.ai.ModelCapabilitiesStore(
            context.getSharedPreferences(com.example.qqaihelper.AiOptionsActivity.PREFS_NAME, 0),
        )
            .save(com.example.qqaihelper.ai.ProviderCapabilities(fileInput = true))
        val uri = android.net.Uri.parse("content://samples/followup")
        shadowOf(context.contentResolver).registerInputStream(uri, "original".byteInputStream())
        viewModel.attach(listOf(uri))
        awaitCondition { !viewModel.state.value.importing }
        val refs = viewModel.state.value.pendingFiles
        assertTrue(viewModel.send("review", attachments = refs))
        awaitCondition { !viewModel.state.value.sending }
        assertTrue(viewModel.send("what do you think?"))
        awaitCondition { !viewModel.state.value.sending }
        val repeated = client.calls.last().filter { it.role == "user" }
        assertEquals(2, repeated.size)
        assertEquals("original", repeated.first().attachments.single().bytes.decodeToString())
        assertEquals("what do you think?", repeated.last().content)
        assertTrue(repeated.last().attachments.isEmpty())
    }

    @Test fun sharedDraftSurvivesSessionChangeAndIsOnlySentOnceWithThisTurn() {
        context.getSharedPreferences(com.example.qqaihelper.AiOptionsActivity.PREFS_NAME, 0).edit()
            .putString(com.example.qqaihelper.AiOptionsActivity.KEY_API_URL, "https://provider.example/v1")
            .putString(com.example.qqaihelper.AiOptionsActivity.KEY_MODEL_NAME, "model")
            .putString(com.example.qqaihelper.ai.ModelCredentials.IDENTITY, "test")
            .commit()
        com.example.qqaihelper.ai.ModelCapabilitiesStore(
            context.getSharedPreferences(com.example.qqaihelper.AiOptionsActivity.PREFS_NAME, 0),
        )
            .save(com.example.qqaihelper.ai.ProviderCapabilities(imageInput = true, fileInput = true))
        val first = android.net.Uri.parse("content://samples/first")
        val second = android.net.Uri.parse("content://samples/second")
        val resolver = shadowOf(context.contentResolver)
        resolver.registerInputStream(first, "one".byteInputStream())
        resolver.registerInputStream(second, "two".byteInputStream())
        val session = requireNotNull(viewModel.state.value.sessionId)
        viewModel.attach(listOf(first, second), fromShare = true)
        awaitCondition { !viewModel.state.value.importing }
        val refs = viewModel.state.value.pendingFiles
        assertEquals(2, refs.size)
        assertTrue(refs.all { it.source == "share" })
        assertTrue(client.calls.isEmpty())
        viewModel.newConversation()
        awaitCondition { viewModel.state.value.sessionId != session }
        assertTrue(viewModel.state.value.pendingFiles.isEmpty())
        viewModel.selectConversation(session)
        awaitCondition { viewModel.state.value.sessionId == session }
        assertEquals(refs, viewModel.state.value.pendingFiles)
        viewModel.removePending(refs.first().id)
        awaitCondition { !viewModel.state.value.importing }
        assertFalse(context.filesDir.resolve("attachments/" + refs.first().id).exists())
        assertTrue(viewModel.send("review", attachments = viewModel.state.value.pendingFiles))
        awaitCondition { !viewModel.state.value.sending }
        assertEquals("two", client.calls.single().single().attachments.single().bytes.decodeToString())
        assertTrue(store.pending(session).isEmpty())
        val id = store.messages(session).first().id
        viewModel.editAndResend(id, "edit")
        awaitCondition { !viewModel.state.value.sending }
        assertEquals("two", client.calls.last().single().attachments.single().bytes.decodeToString())
        assertTrue(viewModel.send("follow up"))
        awaitCondition { !viewModel.state.value.sending }
        assertEquals("two", client.calls.last().first { it.role == "user" }.attachments.single().bytes.decodeToString())
        viewModel.retract(id)
        awaitCondition { viewModel.state.value.messages.isEmpty() }
        assertFalse(context.filesDir.resolve("attachments/" + refs.last().id).exists())
    }

    @Test fun inaccessibleOrDamagedPrivateCopyDoesNotSendEvenThePrompt() {
        context.getSharedPreferences(com.example.qqaihelper.AiOptionsActivity.PREFS_NAME, 0).edit()
            .putString(com.example.qqaihelper.AiOptionsActivity.KEY_API_URL, "https://provider.example/v1")
            .putString(com.example.qqaihelper.AiOptionsActivity.KEY_MODEL_NAME, "model")
            .putString(com.example.qqaihelper.ai.ModelCredentials.IDENTITY, "test").commit()
        com.example.qqaihelper.ai.ModelCapabilitiesStore(
            context.getSharedPreferences(com.example.qqaihelper.AiOptionsActivity.PREFS_NAME, 0),
        )
            .save(com.example.qqaihelper.ai.ProviderCapabilities(fileInput = true))
        val uri = android.net.Uri.parse("content://samples/missing")
        shadowOf(context.contentResolver).registerInputStream(uri, "temporary".byteInputStream())
        viewModel.attach(listOf(uri))
        awaitCondition { !viewModel.state.value.importing }
        val ref = viewModel.state.value.pendingFiles.single()
        context.filesDir.resolve("attachments/" + ref.id).writeText("tampering")
        assertTrue(viewModel.send("review", attachments = listOf(ref)))
        awaitCondition { !viewModel.state.value.sending }
        assertTrue(client.calls.isEmpty())
        assertTrue(viewModel.state.value.messages.last().complete)
        assertTrue(viewModel.state.value.messages.last().content.contains("附件"))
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
