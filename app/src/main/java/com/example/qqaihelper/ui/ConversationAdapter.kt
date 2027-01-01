package com.example.qqaihelper.ui

import android.view.Gravity
import android.widget.FrameLayout
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.RecyclerView
import com.example.qqaihelper.R
import com.example.qqaihelper.ai.ToolHistory
import com.example.qqaihelper.data.ConversationMessage
import com.example.qqaihelper.data.ConversationStore
import com.google.android.material.card.MaterialCardView
import com.google.android.material.color.MaterialColors
import io.noties.markwon.Markwon
import io.noties.markwon.ext.tables.TablePlugin

/** Timeline renderer: user turns are editable/retractable; model process details are collapsible. */
class ConversationAdapter(
    private val onUserLongPress: (ConversationMessage) -> Unit,
    private val onAttachmentClick: (ConversationMessage) -> Unit = {},
) : RecyclerView.Adapter<ConversationAdapter.Holder>() {
    private var rows: List<ConversationMessage> = emptyList()
    private val expandedProcesses = mutableSetOf<Long>()

    fun submitList(value: List<ConversationMessage>) {
        val previous = rows
        val next = value.toList()
        val diff = DiffUtil.calculateDiff(object : DiffUtil.Callback() {
            override fun getOldListSize() = previous.size
            override fun getNewListSize() = next.size
            override fun areItemsTheSame(oldItemPosition: Int, newItemPosition: Int) =
                previous[oldItemPosition].id == next[newItemPosition].id
            override fun areContentsTheSame(oldItemPosition: Int, newItemPosition: Int) =
                previous[oldItemPosition] == next[newItemPosition]
        })
        rows = next
        expandedProcesses.retainAll(next.mapTo(mutableSetOf()) { it.id })
        diff.dispatchUpdatesTo(this)
    }

    override fun getItemCount() = rows.size
    override fun getItemId(position: Int) = rows[position].id
    init { setHasStableIds(true) }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder =
        Holder(parent, onUserLongPress, onAttachmentClick)

    override fun onBindViewHolder(holder: Holder, position: Int) {
        val item = rows[position]
        holder.bind(item, expandedProcesses.contains(item.id)) { expanded ->
            if (expanded) expandedProcesses.add(item.id) else expandedProcesses.remove(item.id)
            val current = holder.bindingAdapterPosition
            if (current != RecyclerView.NO_POSITION) notifyItemChanged(current)
        }
    }

    class Holder(
        parent: ViewGroup,
        private val onUserLongPress: (ConversationMessage) -> Unit,
        private val onAttachmentClick: (ConversationMessage) -> Unit,
    ) : RecyclerView.ViewHolder(
        LinearLayout(parent.context).apply {
            // LinearLayoutManager should create full-width params for vertical rows, but an
            // explicit RecyclerView.LayoutParams keeps the row full-width during real binding.
            layoutParams = RecyclerView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            )
        }
    ) {
        private val context = parent.context
        private val root = itemView as LinearLayout
        private val markwon = Markwon.builder(context)
            .usePlugin(TablePlugin.create(context))
            .build()
        private val outer = FrameLayout(context)
        private val bubble = MaterialCardView(context)
        private val column = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        private val processCard = MaterialCardView(context)
        private val processHeader = TextView(context)
        private val processDetails = LinearLayout(context)
        private val content = TextView(context)
        private val attachment = TextView(context)
        private val loading = LinearLayout(context)
        private val loadingIndicator = ProgressBar(context)
        private val loadingText = TextView(context)

        init {
            root.orientation = LinearLayout.VERTICAL
            root.setPadding(dp(2), dp(5), dp(2), dp(5))
            bubble.radius = context.resources.getDimension(R.dimen.notify_card_corner_radius)
            bubble.cardElevation = 0f
            bubble.strokeWidth = 0
            bubble.addView(column, FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ))
            outer.addView(bubble, FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP or Gravity.LEFT,
            ))
            processCard.radius = context.resources.getDimension(R.dimen.notify_card_corner_radius)
            processCard.setCardBackgroundColor(context.getColor(R.color.notify_card))
            processCard.cardElevation = 0f
            processCard.strokeWidth = 0
            processHeader.minimumHeight = context.resources.getDimensionPixelSize(R.dimen.notify_touch_target_min)
            processHeader.gravity = Gravity.CENTER_VERTICAL
            processHeader.setPadding(dp(14), dp(10), dp(14), dp(10))
            processHeader.textSize = 14f
            processHeader.setTextColor(surfaceVariantColor())
            processDetails.orientation = LinearLayout.VERTICAL
            processDetails.setPadding(dp(14), 0, dp(14), dp(12))
            val processColumn = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                addView(processHeader)
                addView(processDetails)
            }
            processCard.addView(processColumn, FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ))
            content.layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            )
            attachment.layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            )
            content.textSize = 15f
            content.setTextColor(surfaceColor())
            content.setTextIsSelectable(true)
            content.setPadding(dp(14), dp(11), dp(14), dp(11))
            attachment.textSize = 12f
            attachment.setTextColor(surfaceVariantColor())
            attachment.setPadding(dp(12), dp(7), dp(12), dp(7))
            loading.orientation = LinearLayout.HORIZONTAL
            loading.gravity = Gravity.CENTER_VERTICAL
            loadingIndicator.layoutParams = LinearLayout.LayoutParams(dp(18), dp(18))
            loadingText.apply {
                text = "正在等待模型的首个输出…"
                textSize = 13f
                setTextColor(surfaceVariantColor())
                setPadding(dp(8), dp(8), 0, dp(8))
            }
            loading.addView(loadingIndicator)
            loading.addView(loadingText)
            // A wrap-content row prevented Gravity.END from having any free space, so user turns
            // looked left-aligned even though both the row and bubble requested END gravity.
            root.addView(outer, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ))
        }

        fun bind(item: ConversationMessage, expanded: Boolean, onExpand: (Boolean) -> Unit) {
            // RecyclerView reuses this holder while streaming and after a process row is expanded.
            // Keep one view hierarchy and detach its reusable children before rebuilding the row;
            // putting the same TextViews/cards into a fresh column throws "child already has a parent".
            column.removeAllViews()
            val isUser = item.role == ConversationStore.ROLE_USER
            // Conversation roles map to physical screen edges: user on the right, assistant on the left.
            // Gravity.END can resolve to the left edge under an RTL view direction.
            val alignment = if (isUser) Gravity.RIGHT else Gravity.LEFT
            val userBubbleWidthPx = ((context.resources.displayMetrics.widthPixels - dp(36)) *
                USER_BUBBLE_WIDTH_FRACTION).toInt()
            bubble.apply {
                radius = if (isUser) {
                    context.resources.getDimension(R.dimen.notify_card_corner_radius)
                } else 0f
                cardElevation = 0f
                strokeWidth = 0
                setCardBackgroundColor(
                    if (isUser) secondaryContainerColor() else android.graphics.Color.TRANSPARENT,
                )
                layoutParams = FrameLayout.LayoutParams(
                    if (isUser) userBubbleWidthPx else ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    Gravity.TOP or alignment,
                )
            }
            if (isUser) {
                // Let long-press reach the bubble's edit/retract action instead of text selection.
                content.setTextIsSelectable(false)
                content.setTextColor(onSecondaryContainerColor())
                attachment.setTextColor(onSecondaryContainerColor())
                content.text = item.content
                column.addView(content)
                if (!item.attachmentName.isNullOrBlank() || item.attachments.isNotEmpty()) {
                    val names = listOfNotNull(item.attachmentName?.takeIf { it.isNotBlank() }) + item.attachments.map { it.name }
                    attachment.text = "📎 ${names.joinToString("、")}  ·  查看附件"
                    attachment.isClickable = true
                    attachment.setOnClickListener { onAttachmentClick(item) }
                    column.addView(attachment)
                }
                bubble.setOnLongClickListener {
                    onUserLongPress(item)
                    true
                }
            } else {
                content.setTextIsSelectable(true)
                content.setTextColor(surfaceColor())
                bubble.setOnLongClickListener(null)
                val statuses = ToolHistory.statuses(item.toolHistory)
                if (item.events.isNotEmpty() || statuses.isNotEmpty()) {
                    fun outcomeLabel(id: Int) = " · " + context.getString(id)
                    val outcome = when {
                        statuses.any { it in TOOL_FAILURES } -> " · " + context.getString(R.string.chat_tool_failure)
                        !item.complete -> ""
                        "declined" in statuses -> outcomeLabel(R.string.receipt_declined)
                        "sync_pending" in statuses -> outcomeLabel(R.string.receipt_sync_pending)
                        "scheduled" in statuses -> outcomeLabel(R.string.receipt_reminder_scheduled)
                        "canceled" in statuses -> outcomeLabel(R.string.receipt_reminder_canceled)
                        "already_processed" in statuses -> " · " + context.getString(R.string.chat_tool_review)
                        "created" in statuses -> outcomeLabel(R.string.receipt_created)
                        "draft" in statuses -> outcomeLabel(R.string.receipt_draft)
                        "pending" in statuses -> outcomeLabel(R.string.receipt_pending)
                        "updated" in statuses -> outcomeLabel(R.string.receipt_updated)
                        "deleted" in statuses -> outcomeLabel(R.string.receipt_deleted)
                        statuses.isNotEmpty() && statuses.all { it == "unchanged" } -> outcomeLabel(R.string.receipt_unchanged)
                        statuses.any { it !in setOf("ok", "written") } -> outcomeLabel(R.string.receipt_check)
                        statuses.isNotEmpty() -> outcomeLabel(R.string.receipt_executed)
                        "本轮未调用工具，日程未变更" in item.events -> outcomeLabel(R.string.receipt_unused)
                        else -> ""
                    }
                    if (item.events.isEmpty()) {
                        processHeader.text = context.getString(R.string.chat_tool_result) + outcome
                        processHeader.setOnClickListener(null)
                        processHeader.isClickable = false
                        processHeader.isFocusable = false
                        processHeader.contentDescription = null
                    } else {
                        processHeader.text = (if (expanded) "⌄ " else "› ") + context.getString(
                            R.string.chat_process_title, item.events.size
                        ) + outcome
                        processHeader.isFocusable = true
                        val action = if (expanded) R.string.chat_process_collapse else R.string.chat_process_expand
                        processHeader.contentDescription = "${processHeader.text.drop(2)} · ${context.getString(action)}"
                        processHeader.setOnClickListener { onExpand(!expanded) }
                    }
                    processDetails.removeAllViews()
                    if (expanded) {
                        item.events.forEachIndexed { index, event ->
                            processDetails.addView(TextView(context).apply {
                                text = "${index + 1}. $event"
                                textSize = 14f
                                setTextColor(surfaceVariantColor())
                                setPadding(0, dp(4), 0, dp(4))
                            })
                        }
                    }
                    processDetails.visibility = if (expanded) View.VISIBLE else View.GONE
                    column.addView(processCard, LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                    ))
                }
                if (!item.complete) {
                    loadingText.text = when {
                        item.content.isNotEmpty() -> "正在生成回答…"
                        item.events.any { it.startsWith("模型正在思考") } -> "模型正在思考…"
                        else -> "正在等待模型的首个输出…"
                    }
                }
                if (!item.complete && item.content.isEmpty()) {
                    column.addView(loading)
                } else {
                    markwon.setMarkdown(content, item.content)
                    if (item.content.isNotBlank()) column.addView(content)
                    if (!item.complete) column.addView(loading)
                }
            }
        }

        private fun dp(value: Int): Int = (value * context.resources.displayMetrics.density).toInt()

        private fun surfaceColor(): Int = MaterialColors.getColor(
            context,
            com.google.android.material.R.attr.colorOnSurface,
            0xFF202124.toInt(),
        )

        private fun surfaceVariantColor(): Int = MaterialColors.getColor(
            context,
            com.google.android.material.R.attr.colorOnSurfaceVariant,
            0xFF59616B.toInt(),
        )

        private fun secondaryContainerColor(): Int = MaterialColors.getColor(
            context,
            com.google.android.material.R.attr.colorSecondaryContainer,
            0xFFE8DEF8.toInt(),
        )

        private fun onSecondaryContainerColor(): Int = MaterialColors.getColor(
            context,
            com.google.android.material.R.attr.colorOnSecondaryContainer,
            0xFF1D192B.toInt(),
        )

        companion object {
            private const val USER_BUBBLE_WIDTH_FRACTION = 0.84f
            // One successful call in a batch must not obscure a failure or a denied tool.
            private val TOOL_FAILURES = setOf(
                "failed", "execution_failed", "conversion_failed", "unknown_tool", "invalid_arguments",
                "forbidden", "permission_denied", "unavailable", "timeout", "output_limit", "unsupported", "past",
            )
        }
    }
}
