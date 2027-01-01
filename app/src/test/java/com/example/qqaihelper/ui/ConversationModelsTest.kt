package com.example.qqaihelper.ui

import android.app.Application
import android.net.Uri
import android.os.Looper
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import com.example.qqaihelper.AiOptionsActivity
import com.example.qqaihelper.R
import com.example.qqaihelper.agent.ChatCapability
import com.example.qqaihelper.agent.ChatToolPolicy
import com.example.qqaihelper.ai.LlmMessage
import com.example.qqaihelper.ai.ModelServices
import com.example.qqaihelper.ai.ToolCall
import com.example.qqaihelper.ai.ToolHistory
import com.example.qqaihelper.data.AttachmentStore
import com.example.qqaihelper.data.ConversationAttachmentRef
import com.example.qqaihelper.ai.ProviderCapabilities
import com.example.qqaihelper.data.ConversationStore
import java.util.concurrent.TimeUnit
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONObject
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
class ConversationModelsTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val services = ModelServices(app)
    private val labId = services.newId()
    private val personal = MockWebServer()
    private val lab = MockWebServer()
    private val owner = ViewModelStore()
    private lateinit var vm: ConversationViewModel
    private lateinit var store: ConversationStore
    private val session get() = checkNotNull(vm.state.value.sessionId)
    private val labModel get() = services.models().single { it.serviceId == labId }

    @Before fun start() {
        app.getSharedPreferences(AiOptionsActivity.PREFS_NAME, 0).edit().clear().commit()
        app.deleteDatabase("agent_conversations.db")
        store = ConversationStore(app)
        personal.start()
        lab.start()
        save(services.defaultId, "Personal", personal)
        save(labId, "Lab", lab)
        vm = ViewModelProvider(owner, object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T =
                ConversationViewModel(app, store) as T
        })[ConversationViewModel::class.java]
        await { !vm.state.value.loading }
    }

    @After fun stop() {
        owner.clear()
        app.getSharedPreferences("chat_tools", 0).edit().clear().commit()
        personal.shutdown()
        lab.shutdown()
        app.deleteDatabase("agent_conversations.db")
        app.getSharedPreferences("chat_model_choices", 0).edit().clear().commit()
        services.preferences(labId).edit().clear().commit()
        app.getSharedPreferences(AiOptionsActivity.PREFS_NAME, 0).edit().clear().commit()
    }

    private fun save(id: String, name: String, server: MockWebServer, files: Boolean = false) {
        assertTrue(services.save(id, name, server.url("/v1").toString(), "", "same", false, true,
            ProviderCapabilities(fileInput = files, streaming = false), null, null, null))
    }

    @Test fun duplicateNamesRouteToTheSelectedServiceAndChangingDuringSendOnlyAffectsNextTurn() {
        val primary = checkNotNull(services.primary())
        assertEquals(primary.model, labModel.model)
        lab.enqueue(reply("lab-reply"))
        personal.enqueue(reply("personal-reply"))
        vm.selectModel(session, labModel)
        assertTrue(vm.send("one"))
        vm.selectModel(session, primary)
        await { !vm.state.value.sending }
        assertEquals(1, lab.requestCount)
        assertEquals(0, personal.requestCount)
        assertEquals("lab-reply", vm.state.value.messages.last().content)
        assertTrue(vm.state.value.modelName.contains("Personal"))
        assertTrue(vm.send("two"))
        await { !vm.state.value.sending }
        val sent = checkNotNull(personal.takeRequest(1, TimeUnit.SECONDS))
        assertEquals(null, sent.getHeader("Authorization"))
        val body = JSONObject(sent.body.readUtf8())
        assertEquals("same", body.getString("model"))
        val messages = body.getJSONArray("messages")
        val history = (1 until messages.length()).map { messages.getJSONObject(it).getString("content") }
        assertEquals(listOf("one", "lab-reply", "two"), history)
        assertEquals("personal-reply", vm.state.value.messages.last().content)
        assertEquals(primary, services.primary())
    }

    @Test fun sessionSelectionPersistsIndependentlyAcrossRenamesAndIsRemovedWithItsSession() {
        val first = session
        vm.selectModel(first, labModel)
        assertEquals("Personal", services.primary()?.name)
        save(labId, "Research", lab)
        assertEquals("Research", ConversationModels(app).resolve(first).model?.name)
        vm.newConversation()
        await { session != first }
        val second = session
        assertEquals("Personal", vm.currentModel(second).model?.name)
        vm.selectModel(first, null) // Late result from a dialog opened on another chat.
        vm.selectConversation(first)
        await { session == first }
        assertTrue(vm.state.value.modelName.contains("Research"))
        vm.deleteConversation(first)
        await { session == second }
        assertFalse(ConversationModels(app).resolve(first).pinned)
        vm.selectModel(second, labModel)
        vm.clearHistory()
        await { session != second }
        assertFalse(ConversationModels(app).resolve(second).pinned)
    }

    @Test fun removedServiceCannotFallBackToDefaultWithoutAnExplicitChoice() {
        vm.selectModel(session, labModel)
        assertTrue(services.remove(labId))
        assertFalse(vm.send("must not leave the device"))
        assertTrue(vm.state.value.messages.isEmpty())
        assertEquals(app.getString(R.string.chat_service_stale), vm.state.value.error)
        assertEquals(0, personal.requestCount)
        vm.selectModel(session, null)
        assertEquals("Personal", vm.currentModel(session).model?.name)
        assertFalse(vm.currentModel(session).pinned)
    }

    @Test fun changedIdentityCannotReceiveExistingChat() {
        vm.selectModel(session, labModel)
        save(labId, "Lab", personal)
        assertTrue(vm.currentModel(session).unavailable)
        assertFalse(vm.send("private"))
        assertEquals(0, personal.requestCount)
    }

    @Test fun capabilityCheckUsesCurrentServiceAndProtectsTheDraftAndEditedHistory() {
        save(labId, "Lab", lab, files = true)
        val uri = Uri.parse("content://samples/model-switch")
        shadowOf(app.contentResolver).registerInputStream(uri, "private".byteInputStream())
        vm.attach(listOf(uri))
        await { !vm.state.value.importing && vm.state.value.pendingFiles.isNotEmpty() }
        val files = vm.state.value.pendingFiles
        assertFalse(vm.send("review", attachments = files))
        assertEquals(files, vm.state.value.pendingFiles)
        vm.selectModel(session, labModel)
        lab.enqueue(reply("received"))
        assertTrue(vm.send("review", attachments = files))
        await { !vm.state.value.sending }
        assertEquals(1, lab.requestCount)
        val previous = vm.state.value.messages
        vm.selectModel(session, null)
        assertFalse(vm.send("follow-up"))
        vm.editAndResend(previous.first().id, "edited")
        assertFalse(vm.state.value.sending)
        assertEquals(previous, vm.state.value.messages)
        assertEquals(0, personal.requestCount)
    }

    @Test fun switchingAfterTwentyFourMessagesKeepsFirstAttachmentAndOnlyAuthorizedScheduleReceipts() {
        save(services.defaultId, "Personal", personal, files = true)
        save(labId, "Lab", lab, files = true)
        ChatToolPolicy(app).setEnabled(ChatCapability.EDIT, true)
        ChatToolPolicy(app).setEnabled(ChatCapability.FILES, true)
        val first = session
        val files = importFiles(1)
        personal.enqueue(reply("first answer"))
        assertTrue(vm.send("first question", attachments = files))
        await { !vm.state.value.sending }
        val answer = vm.state.value.messages.last()
        val tools = ToolHistory.encode(listOf(
            LlmMessage("assistant", "private-comment", listOf(
                ToolCall("a", "read_file", """{"name":"private-path"}"""),
                ToolCall("b", "update_schedule", """{"input":"private-args"}"""),
            )),
            LlmMessage("tool", """{"status":"ok","message":"private-file"}""", toolCallId = "a"),
            LlmMessage("tool", """{"status":"updated","message":"saved","raw":"private-data"}""", toolCallId = "b"),
        ))
        store.updateAssistant(answer.id, answer.content, listOf("private-event"), true, tools)
        repeat(13) { index ->
            store.addMessage(first, "user", "question-$index")
            store.addMessage(first, "assistant", "answer-$index")
        }
        vm.newConversation()
        await { session != first }
        vm.selectConversation(first)
        await { session == first }
        vm.selectModel(first, labModel)
        lab.enqueue(reply("continued"))
        assertTrue(vm.send("continue"))
        await { !vm.state.value.sending }
        val raw = checkNotNull(lab.takeRequest(1, TimeUnit.SECONDS)).body.readUtf8()
        assertFalse(raw.contains("private-"))
        val messages = JSONObject(raw).getJSONArray("messages")
        assertEquals(32, messages.length()) // System, 28 prior messages, a call/result pair and this turn.
        val content = messages.getJSONObject(1).getJSONArray("content")
        assertEquals("first question", content.getJSONObject(0).getString("text"))
        assertTrue(content.getJSONObject(1).getJSONObject("file").getString("file_data").endsWith("YQ=="))
        val calls = messages.getJSONObject(2).getJSONArray("tool_calls")
        assertEquals(1, calls.length())
        assertEquals("b", calls.getJSONObject(0).getString("id"))
        assertEquals("update_schedule", calls.getJSONObject(0).getJSONObject("function").getString("name"))
        assertEquals("b", messages.getJSONObject(3).getString("tool_call_id"))
        assertEquals("saved", JSONObject(messages.getJSONObject(3).getString("content")).getString("message"))
        assertEquals("first answer", messages.getJSONObject(4).getString("content"))
        repeat(13) { index ->
            assertEquals("question-$index", messages.getJSONObject(5 + index * 2).getString("content"))
            assertEquals("answer-$index", messages.getJSONObject(6 + index * 2).getString("content"))
        }
        assertEquals("continue", messages.getJSONObject(31).getString("content"))
    }

    @Test fun eightFilesAcrossTurnsAreAcceptedButNinthStaysInComposer() {
        save(services.defaultId, "Personal", personal, files = true)
        personal.enqueue(reply("seven"))
        assertTrue(vm.send("seven", attachments = importFiles(7)))
        await { !vm.state.value.sending }
        personal.enqueue(reply("eight"))
        assertTrue(vm.send("eight", attachments = importFiles(1)))
        await { !vm.state.value.sending }
        assertEquals(2, personal.requestCount)
        val history = store.messages(session)
        val pending = importFiles(1)
        assertFalse(vm.send("ninth", attachments = pending))
        assertEquals(history, store.messages(session))
        assertEquals(pending, store.pending(session))
        assertEquals(app.getString(R.string.chat_history_attachment_limit), vm.state.value.error)
        assertEquals(2, personal.requestCount)
    }

    @Test fun priorEightMiBPlusOneByteIsRejectedBeforeReadingOrMutatingHistory() {
        save(services.defaultId, "Personal", personal, files = true)
        val prior = store.createSession().id
        val metadata = ConversationAttachmentRef("a", "old", "text/plain", AttachmentStore.MAX_BYTES, "a".repeat(64))
        store.addMessage(prior, "user", "first", attachments = listOf(metadata))
        vm.selectConversation(prior)
        await { session == prior }
        val pending = importFiles(1)
        val original = store.messages(prior)
        assertFalse(vm.send("over", attachments = pending))
        assertEquals(app.getString(R.string.chat_history_attachment_limit), vm.state.value.error)
        assertEquals(pending, store.pending(prior))
        assertEquals(original, store.messages(prior))
        assertEquals(0, personal.requestCount)
    }

    @Test fun editingAnOlderOverBudgetChatDoesNotTrimTheOriginalAnswer() {
        save(services.defaultId, "Personal", personal, files = true)
        val prior = store.createSession().id
        val metadata = ConversationAttachmentRef("a", "old", "text/plain", AttachmentStore.MAX_BYTES, "a".repeat(64))
        store.addMessage(prior, "user", "first", attachments = listOf(metadata))
        val id = store.addMessage(prior, "user", "second", attachments = listOf(metadata.copy(id = "b", size = 1)))
        store.addMessage(prior, "assistant", "keep this answer")
        vm.selectConversation(prior)
        await { session == prior }
        val before = store.messages(prior)
        vm.editAndResend(id, "edit")
        assertFalse(vm.state.value.sending)
        assertEquals(app.getString(R.string.chat_history_attachment_limit), vm.state.value.error)
        assertEquals(before, store.messages(prior))
        assertEquals(0, personal.requestCount)
    }

    @Test fun contextOverflowExplainsHowToContinueWithoutSendingATruncatedRequest() {
        assertTrue(services.save(labId, "Lab", lab.url("/v1").toString(), "", "same", false, true,
            ProviderCapabilities(contextTokens = 64, streaming = false), null, null, null))
        vm.selectModel(session, labModel)
        assertTrue(vm.send("long question".repeat(100)))
        await { !vm.state.value.sending }
        val notice = vm.state.value.messages.last().content
        assertTrue(notice.contains("完整对话历史"))
        assertTrue(notice.contains("本次请求未发送"))
        assertFalse(notice.contains("未写入"))
        assertEquals(0, lab.requestCount)
    }

    private fun importFiles(count: Int): List<ConversationAttachmentRef> {
        val uris = List(count) {
            Uri.parse("content://samples/" + java.util.UUID.randomUUID()).also { uri ->
                shadowOf(app.contentResolver).registerInputStream(uri, "a".byteInputStream())
            }
        }
        vm.attach(uris)
        await { !vm.state.value.importing && vm.state.value.pendingFiles.size == count }
        return vm.state.value.pendingFiles
    }

    private fun reply(text: String) = MockResponse().setHeader("Content-Type", "application/json")
        .setBody("""{"choices":[{"message":{"role":"assistant","content":"$text"},"finish_reason":"stop"}]}""")

    private fun await(done: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (!done() && System.nanoTime() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(10)
        }
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue("Timed out waiting for conversation state", done())
    }
}
