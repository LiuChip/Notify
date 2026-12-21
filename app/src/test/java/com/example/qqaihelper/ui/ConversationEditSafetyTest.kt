package com.example.qqaihelper.ui

import android.app.Application
import android.os.Looper
import android.view.ContextThemeWrapper
import android.widget.EditText
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import com.example.qqaihelper.R
import com.example.qqaihelper.agent.ToolDescription
import com.example.qqaihelper.ai.LlmClient
import com.example.qqaihelper.ai.LlmMessage
import com.example.qqaihelper.ai.ToolCall
import com.example.qqaihelper.ai.ToolHistory
import com.example.qqaihelper.data.AppGraph
import com.example.qqaihelper.data.Clock
import com.example.qqaihelper.data.ConversationMessage
import com.example.qqaihelper.data.ConversationStore
import com.example.qqaihelper.data.ScheduleDbHelper
import java.time.Instant
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ConversationEditSafetyTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val context = ContextThemeWrapper(app, R.style.Theme_QQAIHelper)

    @Test fun editRequiresConfirmationAndWarnsAboutRetainedEffectsAndResentAttachments() {
        val submitted = mutableListOf<String>()
        val message = ConversationMessage(
            1, "chat", ConversationStore.ROLE_USER, "original", emptyList(), true, 0, "note.txt", "private",
        )
        fun review(): AlertDialog {
            val editor = showMessageEditor(context, message, answerOnly = true, onConfirm = submitted::add)
            val next = editor.getButton(AlertDialog.BUTTON_POSITIVE)
            val input = checkNotNull(editor.findViewById<EditText>(android.R.id.input))
            input.setText(" ")
            assertFalse(next.isEnabled)
            input.setText("edited")
            next.performClick()
            shadowOf(Looper.getMainLooper()).idle()
            return ShadowDialog.getLatestDialog() as AlertDialog
        }

        val confirmation = review()
        val warning = checkNotNull(confirmation.findViewById<TextView>(android.R.id.message)).text
        assertTrue(warning.contains(context.getString(R.string.chat_action_edit_warning)))
        assertTrue(warning.contains(context.getString(R.string.chat_action_effects_remain)))
        assertTrue(warning.contains(context.getString(R.string.chat_action_answer_only)))
        assertTrue(warning.contains(context.getString(R.string.chat_action_resend_attachments)))
        assertFalse(warning.contains("private"))
        confirmation.getButton(AlertDialog.BUTTON_NEGATIVE).performClick()
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(submitted.isEmpty())
        review().getButton(AlertDialog.BUTTON_POSITIVE).performClick()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(listOf("edited"), submitted)
    }

    @Test fun retractionExplainsThatEffectsRemainAndRequiresConfirmation() {
        var count = 0
        val dialog = showMessageRetraction(context) { count++ }
        val warning = checkNotNull(dialog.findViewById<TextView>(android.R.id.message)).text
        assertTrue(warning.contains(context.getString(R.string.chat_action_retract_warning)))
        assertTrue(warning.contains(context.getString(R.string.chat_action_effects_remain)))
        dialog.getButton(AlertDialog.BUTTON_NEGATIVE).performClick()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(0, count)
        showMessageRetraction(context) { count++ }.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(1, count)
    }

    @Test fun trimmedToolCallsStayBlockedAcrossEditsButANewTurnCanStillUseTools() {
        val now = Instant.parse("2026-12-15T09:00:00Z").toEpochMilli()
        val clock = object : Clock { override fun now() = now }
        app.deleteDatabase(ScheduleDbHelper.DATABASE_NAME)
        app.deleteDatabase("agent_conversations.db")
        val graph = AppGraph(app, clock)
        val store = ConversationStore(app)
        val client = RepeatingClient()
        val owner = ViewModelStore()
        try {
            val vm = ViewModelProvider(owner, object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T =
                    ConversationViewModel(app, store, graph.decisionApplier, clock, graph) { client } as T
            })[ConversationViewModel::class.java]
            await { !vm.state.value.loading }
            assertTrue(vm.send("original question"))
            await { !vm.state.value.sending }
            val userId = vm.state.value.messages.first().id
            vm.editAndResend(userId, "no previous tool use")
            await { !vm.state.value.sending }
            assertTrue("create_schedule" in client.toolLists.last())

            client.requestWrite = true
            assertTrue(vm.send("create an event"))
            await { !vm.state.value.sending }
            assertEquals(setOf("created"), ToolHistory.statuses(vm.state.value.messages.last().toolHistory))
            assertEquals(1, graph.items.queryEffective(now).size)

            // The receipt belongs to a later turn. The edit must inspect the entire removed suffix.
            client.requestWrite = false
            vm.editAndResend(userId, "first edit")
            await { !vm.state.value.sending }
            assertTrue(client.toolLists.last().isEmpty())
            val session = checkNotNull(vm.state.value.sessionId)
            assertTrue(ConversationStore.needsAnswerOnlyEdit(store.messages(session).first()))
            assertEquals(listOf(LlmMessage("user", "first edit")), client.requests.last())

            // The provider sends an unsolicited write on the second edit, after receipts are gone.
            client.requestWrite = true
            vm.editAndResend(userId, "another edit")
            await { !vm.state.value.sending }
            assertTrue(client.toolLists.last().isEmpty())
            assertEquals(setOf("unknown_tool"), ToolHistory.statuses(vm.state.value.messages.last().toolHistory))
            assertEquals(1, graph.items.queryEffective(now).size)

            client.requestWrite = false
            assertTrue(vm.send("new turn"))
            await { !vm.state.value.sending }
            assertTrue("create_schedule" in client.toolLists.last())
            val requestsBeforeRetraction = client.requests.size
            vm.retract(userId)
            await { vm.state.value.messages.isEmpty() }
            assertEquals(requestsBeforeRetraction, client.requests.size)
            assertEquals(1, graph.items.queryEffective(now).size)
        } finally {
            owner.clear()
            graph.close()
            store.close()
            app.deleteDatabase(ScheduleDbHelper.DATABASE_NAME)
            app.deleteDatabase("agent_conversations.db")
        }
    }

    private fun await(condition: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (!condition() && System.nanoTime() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(10)
        }
        assertTrue("Conversation did not settle", condition())
    }

    private class RepeatingClient : LlmClient {
        val toolLists = CopyOnWriteArrayList<List<String>>()
        val requests = CopyOnWriteArrayList<List<LlmMessage>>()
        @Volatile var requestWrite = false

        override suspend fun complete(system: String, user: String, timeoutMs: Long): String = error("Unexpected request")
        override suspend fun completeAgent(
            system: String, messages: List<LlmMessage>, tools: List<ToolDescription>, timeoutMs: Long,
            onContent: (String) -> Unit, onThinking: () -> Unit,
        ): LlmMessage {
            requests.add(messages)
            toolLists.add(tools.map { it.name })
            if (!requestWrite || messages.last().role == "tool") return LlmMessage("assistant", "reply")
            val call = ToolCall("write${requests.size}", "create_schedule",
                """{"title":"Event ${requests.size}","start_date":"2026-12-16","end_date":"2026-12-16"}""")
            return LlmMessage("assistant", "", listOf(call))
        }
    }
}
