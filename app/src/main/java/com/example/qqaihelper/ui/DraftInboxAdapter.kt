package com.example.qqaihelper.ui

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import com.example.qqaihelper.R
import com.example.qqaihelper.data.DraftEntry
import com.google.android.material.button.MaterialButton
import org.json.JSONObject

class DraftInboxAdapter(
    private val onAccept: (DraftEntry) -> Unit,
    private val onDismiss: (DraftEntry) -> Unit
) : RecyclerView.Adapter<DraftInboxAdapter.Holder>() {
    private var entries: List<DraftEntry> = emptyList()

    fun submitList(value: List<DraftEntry>) {
        entries = value
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder = Holder(
        LayoutInflater.from(parent.context).inflate(R.layout.row_draft_inbox, parent, false)
    )

    override fun getItemCount(): Int = entries.size

    override fun onBindViewHolder(holder: Holder, position: Int) {
        val entry = entries[position]
        val title = runCatching { JSONObject(entry.proposedJson).optString("title") }.getOrNull().orEmpty()
        holder.summary.text = title.takeIf { it.isNotBlank() } ?: entry.rawContent
        holder.reason.text = entry.reason
        holder.preview.text = holder.itemView.context.getString(
            R.string.draft_content_preview, entry.rawContent, entry.proposedJson
        )
        holder.accept.setOnClickListener { onAccept(entry) }
        holder.dismiss.setOnClickListener { onDismiss(entry) }
        holder.itemView.setOnClickListener {
            android.app.AlertDialog.Builder(holder.itemView.context)
                .setTitle(R.string.draft_inspect_title)
                .setMessage(holder.itemView.context.getString(R.string.draft_inspect_content, entry.rawContent, entry.proposedJson, entry.reason))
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
    }
}
