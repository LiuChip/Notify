package com.example.qqaihelper.ui

import android.content.Intent
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import android.widget.Toast
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.RecyclerView
import com.example.qqaihelper.BaseActivity
import com.example.qqaihelper.DraftInboxActivity
import com.example.qqaihelper.HomeActivity
import com.example.qqaihelper.R
import com.example.qqaihelper.data.NotificationProcessingStore.Entry
import com.example.qqaihelper.data.NotificationProcessingStore.Status
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import java.time.format.FormatStyle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class NotificationHistoryActivity : BaseActivity() {
    private val graph by lazy { HomeActivity.graphFor(this) }
    private val history = HistoryAdapter()
    private val retrying = mutableSetOf<String>()
    private var loadJob: Job? = null
    private val timestamp by lazy {
        DateTimeFormatter.ofLocalizedDateTime(FormatStyle.SHORT)
            .withLocale(resources.configuration.locales[0])
            .withZone(ZoneId.systemDefault())
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_notification_history)
        title = getString(R.string.notification_history_title)
        findViewById<MaterialToolbar>(R.id.notificationHistoryToolbar).setNavigationOnClickListener { finish() }
        findViewById<RecyclerView>(R.id.notificationHistoryRows).adapter = history
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    private fun refresh() {
        loadJob?.cancel()
        loadJob = lifecycleScope.launch {
            val (entries, pending) = withContext(Dispatchers.IO) {
                graph.notificationProcessing.listRecent() to graph.drafts.pendingCount()
            }
            history.show(entries, pending)
        }
    }

    private fun openDrafts() = startActivity(Intent(this, DraftInboxActivity::class.java))

    private fun localTime(iso: String): String = try {
        timestamp.format(Instant.parse(iso))
    } catch (_: DateTimeParseException) {
        iso
    }

    private class Row(view: View) : RecyclerView.ViewHolder(view)

    /** Keep the inbox reachable even if no notification record exists for a manual or chat draft. */
    private inner class HistoryAdapter : RecyclerView.Adapter<Row>() {
        private var entries = emptyList<Entry>()
        private var pendingCount: Int? = null

        fun show(items: List<Entry>, pending: Int) {
            if (pending == pendingCount && items == entries) return
            entries = items
            pendingCount = pending
            notifyDataSetChanged()
        }

        override fun getItemCount() = entries.size + 1

        override fun getItemViewType(position: Int) =
            if (position == 0) R.layout.row_notification_history_header else R.layout.row_notification_history

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            Row(layoutInflater.inflate(viewType, parent, false))

        override fun onBindViewHolder(holder: Row, position: Int) {
            val row = holder.itemView
            if (position == 0) {
                row.findViewById<View>(R.id.notificationHistoryDrafts).setOnClickListener { openDrafts() }
                row.findViewById<TextView>(R.id.notificationHistoryDraftCount).text = when (val count = pendingCount) {
                    null -> ""
                    0 -> getString(R.string.notification_history_no_pending)
                    else -> getString(R.string.notification_history_pending, count)
                }
                row.findViewById<View>(R.id.notificationHistoryEmpty).isVisible = pendingCount != null && entries.isEmpty()
                row.findViewById<View>(R.id.notificationHistoryInfo).setOnClickListener {
                    MaterialAlertDialogBuilder(this@NotificationHistoryActivity)
                        .setTitle(R.string.notification_history_help)
                        .setMessage(R.string.notification_history_retention)
                        .setPositiveButton(R.string.notification_history_close, null)
                        .show()
                }
                return
            }
            val entry = entries[position - 1]
            row.findViewById<TextView>(R.id.notificationHistorySource).text =
                entry.request.sourceApp ?: getString(R.string.notification_history_title)
            row.findViewById<TextView>(R.id.notificationHistoryPreview).apply {
                text = entry.request.rawContent.take(150).trim().replace(Regex("\\s+"), " ")
                isVisible = text.isNotEmpty()
            }
            row.findViewById<TextView>(R.id.notificationHistoryStatus).apply {
                text = "${statusLabel(entry.status)} · ${localTime(entry.updatedAt)}"
                setTextColor(getColor(if (entry.status == Status.WAITING_CONFIRMATION) R.color.notify_action else R.color.notify_muted))
            }
            row.setOnClickListener { showDetails(entry) }
        }
    }

    private fun showDetails(entry: Entry) {
        val result = when {
            entry.itemIds.isNotEmpty() -> getString(R.string.notification_history_item_ids, entry.itemIds.joinToString { "#$it" })
            entry.draftId != null -> getString(R.string.notification_history_draft_id, entry.draftId)
            else -> "—"
        }
        val message = getString(
            R.string.notification_history_detail,
            entry.request.sourceApp ?: "—",
            entry.request.sourceSender ?: "—",
            statusLabel(entry.status),
            localTime(entry.updatedAt),
            result,
            entry.errorKind ?: "—",
            entry.request.rawContent.take(4_000)
        )
        val builder = MaterialAlertDialogBuilder(this)
            .setTitle(statusLabel(entry.status))
            .setMessage(message)
        if (entry.status in setOf(Status.FAILED, Status.RECOVERABLE, Status.WAITING_MODEL)) {
            builder.setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.notification_history_retry) { _, _ -> retry(entry.id) }
        } else {
            builder.setPositiveButton(R.string.notification_history_close, null)
        }
        if (entry.draftId != null || entry.status == Status.WAITING_CONFIRMATION) {
            builder.setNeutralButton(R.string.notification_history_drafts) { _, _ -> openDrafts() }
        }
        builder.show()
    }

    private fun retry(id: String) {
        Toast.makeText(this, R.string.notification_history_retrying, Toast.LENGTH_SHORT).show()
        if (!retrying.add(id)) return
        lifecycleScope.launch {
            try {
                graph.retryNotification(id, coroutineContext.job).await()
                val status = withContext(Dispatchers.IO) { graph.notificationProcessing.get(id)?.status }
                Toast.makeText(this@NotificationHistoryActivity, statusLabel(status), Toast.LENGTH_LONG).show()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                Toast.makeText(this@NotificationHistoryActivity, R.string.notification_status_failed, Toast.LENGTH_LONG).show()
            } finally {
                retrying.remove(id)
                refresh()
            }
        }
    }

    private fun statusLabel(status: Status?): String = getString(when (status) {
        Status.FILTERED -> R.string.notification_status_filtered
        Status.QUEUED -> R.string.notification_status_queued
        Status.RUNNING -> R.string.notification_status_running
        Status.WAITING_MODEL -> R.string.notification_status_waiting_model
        Status.WAITING_CONFIRMATION -> R.string.notification_status_waiting_confirmation
        Status.SUCCEEDED -> R.string.notification_status_succeeded
        Status.IGNORED -> R.string.notification_status_ignored
        Status.FAILED -> R.string.notification_status_failed
        Status.RECOVERABLE -> R.string.notification_status_recoverable
        Status.CANCELLED -> R.string.notification_status_cancelled
        null -> R.string.notification_status_failed
    })
}
