package com.example.qqaihelper.ui

import android.content.Context
import android.view.ContextThemeWrapper
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import androidx.core.view.descendants
import androidx.test.core.app.ApplicationProvider
import com.example.qqaihelper.R
import com.example.qqaihelper.ai.LlmMessage
import com.example.qqaihelper.ai.ToolCall
import com.example.qqaihelper.ai.ToolHistory
import com.example.qqaihelper.data.ConversationMessage
import com.example.qqaihelper.data.ConversationStore
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ConversationToolOutcomeTest {
    private val context = ContextThemeWrapper(ApplicationProvider.getApplicationContext<Context>(), R.style.Theme_QQAIHelper)

    @Test fun reminderReceiptsWithoutDetailsDoNotOfferExpansion() {
        val holder = ConversationAdapter({}).onCreateViewHolder(FrameLayout(context), 0)
        for ((status, label) in listOf(
            "scheduled" to R.string.receipt_reminder_scheduled,
            "canceled" to R.string.receipt_reminder_canceled,
        )) {
            val history = ToolHistory.encode(listOf(
                LlmMessage("assistant", "", listOf(ToolCall("1", "update_schedule", "{}"))),
                LlmMessage("tool", """{"status":"$status"}""", toolCallId = "1"),
            ))
            val message = ConversationMessage(
                2, "chat", ConversationStore.ROLE_ASSISTANT, "OK", emptyList(), true, 0, null, null, history,
            )
            holder.bind(message, false) {}
            val receipt = (holder.itemView as ViewGroup).descendants.filterIsInstance<TextView>()
                .single { it.text.contains(context.getString(label)) }
            assertFalse(receipt.isClickable)
            assertTrue(receipt.minimumHeight >= context.resources.getDimensionPixelSize(R.dimen.notify_touch_target_min))
        }
    }

    @Test fun failedToolIsVisibleEvenWhenTheModelClaimsSuccessAndAnotherToolSucceeded() {
        val holder = ConversationAdapter({}).onCreateViewHolder(FrameLayout(context), 0)
        val history = ToolHistory.encode(listOf(
            LlmMessage("assistant", "", listOf(
                ToolCall("1", "create_schedule", "{}"), ToolCall("2", "create_reminder", "{}"),
            )),
            LlmMessage("tool", """{"status":"created"}""", toolCallId = "1"),
            LlmMessage("tool", """{"status":"permission_denied"}""", toolCallId = "2"),
        ))
        val message = ConversationMessage(
            2, "chat", ConversationStore.ROLE_ASSISTANT, "Both operations succeeded.",
            listOf("Event created", "Reminder denied"), true, 0, null, null, history,
        )
        val failure = context.getString(R.string.chat_tool_failure)
        fun hasWarning() = (holder.itemView as ViewGroup).descendants.filterIsInstance<TextView>()
            .any { it.text.contains(failure) }

        holder.bind(message, expanded = false) {}
        assertTrue(hasWarning())
        holder.bind(message.copy(events = emptyList()), expanded = false) {}
        assertTrue(hasWarning())
        holder.bind(message.copy(toolHistory = "[]"), expanded = false) {}
        assertFalse(hasWarning())
    }
}
