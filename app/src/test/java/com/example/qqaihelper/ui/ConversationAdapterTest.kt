package com.example.qqaihelper.ui

import android.content.Context
import android.view.View
import android.view.ViewGroup
import android.view.Gravity
import android.text.Spanned
import io.noties.markwon.core.spans.StrongEmphasisSpan
import io.noties.markwon.ext.tables.TableRowSpan
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.view.ContextThemeWrapper
import com.example.qqaihelper.R
import androidx.test.core.app.ApplicationProvider
import com.example.qqaihelper.data.ConversationMessage
import com.example.qqaihelper.data.ConversationStore
import com.google.android.material.card.MaterialCardView
import com.google.android.material.color.MaterialColors
import org.junit.Assert.assertTrue
import org.junit.Assert.assertFalse
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ConversationAdapterTest {
    private val context = ContextThemeWrapper(
        ApplicationProvider.getApplicationContext<Context>(), R.style.Theme_QQAIHelper
    )

    @Test fun expandingProcessAndStreamingRebindDoNotReuseAttachedChildViews() {
        var longPressed: ConversationMessage? = null
        val adapter = ConversationAdapter(onUserLongPress = { longPressed = it })
        val parent = FrameLayout(context)
        val holder = adapter.onCreateViewHolder(parent, 0)
        val assistant = message(2, ConversationStore.ROLE_ASSISTANT, "", listOf("已读取上下文"), complete = false)
        var expanded = false

        holder.bind(assistant, expanded) { expanded = it }
        val processHeader = findText(holder.itemView, context.getString(R.string.chat_process_title, 1))
        assertTrue(processHeader.performClick())
        assertTrue(expanded)

        // This is the same rebind RecyclerView performs after expanding the process timeline.
        holder.bind(assistant, expanded) { expanded = it }
        val details = findText(holder.itemView, "已读取上下文")
        val processColumn = processHeader.parent as LinearLayout
        assertEquals(LinearLayout.VERTICAL, processColumn.orientation)
        assertEquals(processColumn, details.parent.parent)
        // Streaming updates rebind the same holder, then list movement may reuse it for a user row.
        holder.bind(assistant.copy(content = "Partial answer", events = assistant.events + "回答开始"), expanded) { expanded = it }
        holder.bind(message(1, ConversationStore.ROLE_USER, "Question", emptyList()), false) { }
        holder.bind(assistant.copy(content = "Final answer", complete = true), expanded) { expanded = it }
    }

    @Test fun userTurnHasARealRightAlignedWideBubbleAndAssistantUsesFullRowWidth() {
        var longPressed: ConversationMessage? = null
        val metrics = context.resources.displayMetrics
        val oldWidth = metrics.widthPixels
        val oldDensity = metrics.density
        metrics.widthPixels = 1080
        metrics.density = 3f
        try {
            val adapter = ConversationAdapter(onUserLongPress = { longPressed = it })
            val parent = FrameLayout(context)
            val holder = adapter.onCreateViewHolder(parent, 0)
            val user = message(1, ConversationStore.ROLE_USER, "A question for the model", emptyList())

            holder.bind(user, false) { }

            val root = holder.itemView as LinearLayout
            assertEquals(
                "each conversation row must occupy the RecyclerView content width",
                ViewGroup.LayoutParams.MATCH_PARENT,
                root.layoutParams.width,
            )
            val row = root.getChildAt(0) as FrameLayout
            assertEquals("row must occupy the available width for edge gravity to work", ViewGroup.LayoutParams.MATCH_PARENT, row.layoutParams.width)
            val userBubble = row.getChildAt(0) as MaterialCardView
            assertEquals(Gravity.TOP or Gravity.RIGHT, (userBubble.layoutParams as FrameLayout.LayoutParams).gravity)
            assertEquals(
                MaterialColors.getColor(context, com.google.android.material.R.attr.colorSecondaryContainer, 0),
                userBubble.cardBackgroundColor.defaultColor,
            )
            assertEquals(
                MaterialColors.getColor(context, com.google.android.material.R.attr.colorOnSecondaryContainer, 0),
                findText(holder.itemView, user.content).currentTextColor,
            )
            assertTrue(
                "user message should have a broad bubble measured in pixels, not a narrow unscaled dp value",
                userBubble.layoutParams.width >= (context.resources.displayMetrics.widthPixels * 0.75f).toInt(),
            )
            root.measure(
                View.MeasureSpec.makeMeasureSpec(metrics.widthPixels, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(1920, View.MeasureSpec.AT_MOST),
            )
            root.layout(0, 0, metrics.widthPixels, root.measuredHeight)
            assertTrue(
                "user bubble should align to the right edge of the measured row: left=${userBubble.left}, right=${userBubble.right}, row=${row.width}",
                userBubble.right >= row.width - 1,
            )
            assertTrue("long press should open message edit/retract actions", userBubble.performLongClick())
            assertEquals(user, longPressed)

            holder.bind(message(2, ConversationStore.ROLE_ASSISTANT, "Answer", emptyList()), false) { }
            val assistantRow = root.getChildAt(0) as FrameLayout
            val assistantBubble = assistantRow.getChildAt(0) as MaterialCardView
            assertEquals("assistant response should use the full conversation width", ViewGroup.LayoutParams.MATCH_PARENT, assistantBubble.layoutParams.width)
        } finally {
            metrics.widthPixels = oldWidth
            metrics.density = oldDensity
        }
    }

    @Test fun assistantMarkdownIsRenderedAsStyledTextInsteadOfRawMarkup() {
        val adapter = ConversationAdapter(onUserLongPress = {})
        val parent = FrameLayout(context)
        val holder = adapter.onCreateViewHolder(parent, 0)
        val markdown = "## Summary\n\nA **bold** answer with `inline code`.\n\n- first\n- second"

        holder.bind(message(2, ConversationStore.ROLE_ASSISTANT, markdown, emptyList()), false) { }

        val rendered = findText(holder.itemView, "Summary")
        assertFalse(rendered.text.toString().contains("**"))
        assertFalse(rendered.text.toString().contains("`"))
        assertTrue(rendered.text is Spanned)
        val bold = (rendered.text as Spanned).getSpans(0, rendered.text.length, StrongEmphasisSpan::class.java)
        assertTrue("Markdown emphasis should produce native text spans", bold.isNotEmpty())

        val tableMarkdown = "| Topic | Result |\n| --- | --- |\n| Layout | Full width |"
        holder.bind(message(3, ConversationStore.ROLE_ASSISTANT, tableMarkdown, emptyList()), false) { }
        val table = firstTextView(holder.itemView)
        assertFalse("GFM table markup should not be shown as raw text", table.text.toString().contains("|"))
        assertTrue(
            "Markdown table should be rendered with native table spans",
            (table.text as Spanned).getSpans(0, table.text.length, TableRowSpan::class.java).size >= 2,
        )
    }

    private fun findText(view: View, snippet: String): TextView {
        if (view is TextView && view.text.toString().contains(snippet)) return view
        if (view is ViewGroup) {
            for (index in 0 until view.childCount) {
                runCatching { findText(view.getChildAt(index), snippet) }.getOrNull()?.let { return it }
            }
        }
        throw AssertionError("Text not found: $snippet")
    }

    private fun firstTextView(view: View): TextView {
        if (view is TextView) return view
        if (view is ViewGroup) {
            for (index in 0 until view.childCount) {
                runCatching { firstTextView(view.getChildAt(index)) }.getOrNull()?.let { return it }
            }
        }
        throw AssertionError("TextView not found")
    }

    private fun message(
        id: Long,
        role: String,
        content: String,
        events: List<String>,
        complete: Boolean = true,
    ) = ConversationMessage(id, "session", role, content, events, complete, 1L, null, null)
}
