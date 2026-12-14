package com.example.qqaihelper.ui

import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.RecyclerView
import com.example.qqaihelper.data.ConversationMessage
import com.example.qqaihelper.data.ConversationStore
import com.google.android.material.card.MaterialCardView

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
    ) : RecyclerView.ViewHolder(LinearLayout(parent.context)) {
        private val context = parent.context
        private val root = itemView as LinearLayout
        private val outer = LinearLayout(context)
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
            outer.orientation = LinearLayout.VERTICAL
            processCard.radius = dp(16).toFloat()
            processCard.cardElevation = 0f
            processCard.strokeWidth = dp(1)
            processHeader.setPadding(dp(14), dp(10), dp(14), dp(10))
            processHeader.textSize = 12f
            processHeader.setTextColor(0xFF59616B.toInt())
            processDetails.orientation = LinearLayout.VERTICAL
            processDetails.setPadding(dp(14), 0, dp(14), dp(12))
            processCard.addView(processHeader)
            content.textSize = 15f
            content.setTextColor(0xFF202124.toInt())
            content.setTextIsSelectable(true)
            content.setPadding(dp(14), dp(11), dp(14), dp(11))
            attachment.textSize = 12f
            attachment.setTextColor(0xFF59616B.toInt())
            attachment.setPadding(dp(12), dp(7), dp(12), dp(7))
            loading.orientation = LinearLayout.HORIZONTAL
            loading.gravity = Gravity.CENTER_VERTICAL
            loadingIndicator.layoutParams = LinearLayout.LayoutParams(dp(18), dp(18))
            loadingText.apply {
                text = "正在等待模型的首个输出…"
                textSize = 13f
                setTextColor(0xFF59616B.toInt())
                setPadding(dp(8), dp(8), 0, dp(8))
            }
            loading.addView(loadingIndicator)
            loading.addView(loadingText)
            root.addView(outer)
        }

        fun bind(item: ConversationMessage, expanded: Boolean, onExpand: (Boolean) -> Unit) {
            outer.removeAllViews()
            val isUser = item.role == ConversationStore.ROLE_USER
            val alignment = if (isUser) Gravity.END else Gravity.START
            val maxWidth = (context.resources.displayMetrics.widthPixels * 0.84f).toInt()
            val maxWidthDp = (maxWidth / context.resources.displayMetrics.density).toInt()
            val bubble = MaterialCardView(context).apply {
                radius = dp(if (isUser) 20 else 12).toFloat()
                cardElevation = 0f
                setCardBackgroundColor(if (isUser) 0xFFE8EEF9.toInt() else 0xFFF4F5F6.toInt())
                strokeWidth = 0
                layoutParams = LinearLayout.LayoutParams(maxWidthDp, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    gravity = alignment
                }
            }
            val column = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
            if (isUser) {
                content.text = item.content
                column.addView(content)
                if (!item.attachmentName.isNullOrBlank()) {
                    attachment.text = "📎 ${item.attachmentName}  ·  查看已读取内容"
                    attachment.isClickable = true
                    attachment.setOnClickListener { onAttachmentClick(item) }
                    column.addView(attachment)
                }
                bubble.setOnLongClickListener {
                    onUserLongPress(item)
                    true
                }
            } else {
                if (item.events.isNotEmpty()) {
                    processHeader.text = (if (expanded) "⌄ " else "› ") + "模型过程 · ${item.events.size} 步"
                    processHeader.isClickable = true
                    processHeader.setOnClickListener { onExpand(!expanded) }
                    processDetails.removeAllViews()
                    if (expanded) {
                        item.events.forEachIndexed { index, event ->
                            processDetails.addView(TextView(context).apply {
                                text = "${index + 1}. $event"
                                textSize = 12f
                                setTextColor(0xFF59616B.toInt())
                                setPadding(0, dp(4), 0, dp(4))
                            })
                        }
                    }
                    processDetails.visibility = if (expanded) View.VISIBLE else View.GONE
                    if (processCard.childCount > 1) processCard.removeViewAt(1)
                    if (processDetails.parent == null) processCard.addView(processDetails)
                    column.addView(processCard)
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
                    content.text = item.content
                    if (item.content.isNotBlank()) column.addView(content)
                    if (!item.complete) column.addView(loading)
                }
            }
            bubble.addView(column)
            outer.gravity = alignment
            outer.addView(bubble)
        }

        private fun dp(value: Int): Int = (value * context.resources.displayMetrics.density).toInt()
    }
}
