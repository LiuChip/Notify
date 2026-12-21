package com.example.qqaihelper.ui

import android.content.Intent
import android.os.Bundle
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.lifecycle.lifecycleScope
import com.example.qqaihelper.BaseActivity
import com.example.qqaihelper.DraftInboxActivity
import com.example.qqaihelper.HomeActivity
import com.example.qqaihelper.R
import com.google.android.material.appbar.MaterialToolbar
import com.example.qqaihelper.data.NotificationProcessingStore
import com.google.android.material.card.MaterialCardView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class NotificationHistoryActivity : BaseActivity() {
    private val graph by lazy { HomeActivity.graphFor(this) }
    private lateinit var rows: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        title = getString(R.string.notification_history_title)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, 0, 0, dp(20))
        }
        root.addView(MaterialToolbar(this).apply {
            title = getString(R.string.notification_history_title)
            navigationIcon = androidx.appcompat.content.res.AppCompatResources.getDrawable(this@NotificationHistoryActivity, R.drawable.ic_arrow_back)
            setNavigationOnClickListener { finish() }
        })
        root.addView(TextView(this).apply {
            setText(R.string.notification_history_retention)
            textSize = 14f
            setTextColor(resolveColor(com.google.android.material.R.attr.colorOnSurfaceVariant))
            setPadding(dp(20), dp(4), dp(20), dp(12))
        })
        rows = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), 0, dp(20), 0)
        }
        root.addView(ScrollView(this).apply { addView(rows) }, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(root)
        refresh()
    }

    private fun refresh() {
        rows.removeAllViews()
        lifecycleScope.launch {
            val entries = withContext(Dispatchers.IO) { graph.notificationProcessing.listRecent() }
            if (entries.isEmpty()) {
                rows.addView(TextView(this@NotificationHistoryActivity).apply {
                    setText(R.string.notification_history_empty)
                    setPadding(0, dp(24), 0, dp(12))
                })
                return@launch
            }
            entries.forEach { entry ->
                val card = MaterialCardView(this@NotificationHistoryActivity).apply {
                    radius = dp(16).toFloat()
                    cardElevation = 0f
                    setCardBackgroundColor(resolveColor(com.google.android.material.R.attr.colorSurfaceContainerLow))
                    setOnClickListener { showDetails(entry) }
                }
                val content = LinearLayout(this@NotificationHistoryActivity).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(dp(16), dp(12), dp(16), dp(12))
                }
                content.addView(TextView(this@NotificationHistoryActivity).apply {
                    text = "${entry.request.sourceApp ?: getString(R.string.notification_history_title)} · ${statusLabel(entry.status)}"
                    textSize = 16f
                    setTextColor(resolveColor(com.google.android.material.R.attr.colorOnSurface))
                })
                content.addView(TextView(this@NotificationHistoryActivity).apply {
                    text = entry.request.rawContent.replace(Regex("\\s+"), " ").take(150)
                    maxLines = 2
                    textSize = 14f
                    setTextColor(resolveColor(com.google.android.material.R.attr.colorOnSurfaceVariant))
                })
                content.addView(TextView(this@NotificationHistoryActivity).apply {
                    text = entry.updatedAt
                    textSize = 12f
                    setTextColor(resolveColor(com.google.android.material.R.attr.colorOnSurfaceVariant))
                })
                card.addView(content)
                rows.addView(card, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(10) })
            }
        }
    }

    private fun showDetails(entry: NotificationProcessingStore.Entry) {
        val result = when {
            entry.itemIds.isNotEmpty() -> entry.itemIds.joinToString(prefix = "事项 ") { "#$it" }
            entry.draftId != null -> "草稿 #${entry.draftId}"
            else -> "—"
        }
        val message = getString(
            R.string.notification_history_detail,
            entry.request.sourceApp ?: "—",
            entry.request.sourceSender ?: "—",
            statusLabel(entry.status),
            entry.updatedAt,
            result,
            entry.errorKind ?: "—",
            entry.request.rawContent.take(4_000)
        )
        val retryable = entry.status in setOf(
            NotificationProcessingStore.Status.FAILED,
            NotificationProcessingStore.Status.RECOVERABLE,
            NotificationProcessingStore.Status.WAITING_MODEL
        )
        val builder = MaterialAlertDialogBuilder(this)
            .setTitle(statusLabel(entry.status))
            .setMessage(message)
        if (retryable) builder.setPositiveButton(R.string.notification_history_retry) { _, _ -> retry(entry.id) }
        else builder.setPositiveButton(R.string.notification_history_close, null)
        if (entry.draftId != null) builder.setNeutralButton(R.string.notification_history_drafts) { _, _ ->
            startActivity(Intent(this, DraftInboxActivity::class.java))
        }
        builder.show()
    }

    private fun retry(id: String) {
        lifecycleScope.launch {
            try {
                graph.retryNotification(id, currentCoroutineContext()[kotlinx.coroutines.Job]!!).await()
                val status = withContext(Dispatchers.IO) { graph.notificationProcessing.get(id)?.status }
                Toast.makeText(this@NotificationHistoryActivity, statusLabel(status), Toast.LENGTH_LONG).show()
            } catch (error: Exception) {
                Toast.makeText(this@NotificationHistoryActivity, getString(R.string.notification_status_failed), Toast.LENGTH_LONG).show()
            } finally {
                refresh()
            }
        }
    }

    private fun statusLabel(status: NotificationProcessingStore.Status?): String = getString(when (status) {
        NotificationProcessingStore.Status.FILTERED -> R.string.notification_status_filtered
        NotificationProcessingStore.Status.QUEUED -> R.string.notification_status_queued
        NotificationProcessingStore.Status.RUNNING -> R.string.notification_status_running
        NotificationProcessingStore.Status.WAITING_MODEL -> R.string.notification_status_waiting_model
        NotificationProcessingStore.Status.WAITING_CONFIRMATION -> R.string.notification_status_waiting_confirmation
        NotificationProcessingStore.Status.SUCCEEDED -> R.string.notification_status_succeeded
        NotificationProcessingStore.Status.IGNORED -> R.string.notification_status_ignored
        NotificationProcessingStore.Status.FAILED -> R.string.notification_status_failed
        NotificationProcessingStore.Status.RECOVERABLE -> R.string.notification_status_recoverable
        NotificationProcessingStore.Status.CANCELLED -> R.string.notification_status_cancelled
        null -> R.string.notification_status_failed
    })

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private fun resolveColor(attribute: Int): Int {
        val typed = obtainStyledAttributes(intArrayOf(attribute))
        return try { typed.getColor(0, 0) } finally { typed.recycle() }
    }
}
