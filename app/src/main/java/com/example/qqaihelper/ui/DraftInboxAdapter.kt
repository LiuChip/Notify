package com.example.qqaihelper.ui

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.isVisible
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.example.qqaihelper.R
import com.example.qqaihelper.data.Action
import com.example.qqaihelper.data.DraftEntry
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder

class DraftInboxAdapter(
    private val onAccept: (DraftEntry) -> Unit,
    private val onDismiss: (DraftEntry) -> Unit
) : ListAdapter<DraftEntry, DraftInboxAdapter.Holder>(object : DiffUtil.ItemCallback<DraftEntry>() {
    override fun areItemsTheSame(oldItem: DraftEntry, newItem: DraftEntry) = oldItem.id == newItem.id
    override fun areContentsTheSame(oldItem: DraftEntry, newItem: DraftEntry) = oldItem == newItem
}) {
    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder = Holder(
        LayoutInflater.from(parent.context).inflate(R.layout.row_draft_inbox, parent, false)
    )

    override fun onBindViewHolder(holder: Holder, position: Int) {
        val entry = getItem(position)
        val context = holder.itemView.context
        val proposed = entry.editableDecision()
        val title = proposed?.title?.trim()?.takeIf(String::isNotEmpty)
        val original = entry.rawContent.trim()
        holder.summary.text = title ?: original.ifBlank { context.getString(R.string.draft_inspect_title) }
        val action = when (proposed?.action) {
            Action.CREATE -> R.string.data_draft_new
            Action.UPDATE -> R.string.data_draft_update
            else -> R.string.data_draft_reason
        }
        val time = formatDataTime(entry.createdAt, context.resources.configuration.locales[0])
        holder.reason.text = listOf(context.getString(action), time).joinToString(" · ")
        holder.preview.text = original
        holder.preview.isVisible = original.isNotBlank() && title != null && original != title
        holder.accept.setOnClickListener { onAccept(entry) }
        holder.dismiss.setOnClickListener { onDismiss(entry) }
        holder.itemView.setOnClickListener {
            MaterialAlertDialogBuilder(context)
                .setTitle(R.string.draft_inspect_title)
                .setMessage(context.getString(R.string.data_draft_details, entry.rawContent, entry.proposedJson, entry.reason))
                .setPositiveButton(android.R.string.ok, null)
                .show()
        }
    }

    class Holder(view: View) : RecyclerView.ViewHolder(view) {
        val summary: TextView = view.findViewById(R.id.draftSummary)
        val reason: TextView = view.findViewById(R.id.draftReason)
        val preview: TextView = view.findViewById(R.id.draftPreview)
        val accept: MaterialButton = view.findViewById(R.id.draftAccept)
        val dismiss: MaterialButton = view.findViewById(R.id.draftDismiss)

        init {
            val config = view.resources.configuration
            if (config.screenWidthDp < 360 || config.fontScale > 1.15f) {
                view.findViewById<LinearLayout>(R.id.draftActions).orientation = LinearLayout.VERTICAL
            }
        }
    }
}
