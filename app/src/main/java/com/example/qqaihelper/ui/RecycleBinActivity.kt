package com.example.qqaihelper.ui

import android.database.sqlite.SQLiteException
import android.os.Bundle
import android.view.View
import android.widget.LinearLayout
import android.widget.Toast
import androidx.lifecycle.lifecycleScope
import com.example.qqaihelper.BaseActivity
import com.example.qqaihelper.HomeActivity
import com.example.qqaihelper.R
import com.example.qqaihelper.data.Item
import com.example.qqaihelper.data.ItemType
import com.example.qqaihelper.reminder.ReminderScheduler
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** User-facing list of soft-deleted schedule items. */
class RecycleBinActivity : BaseActivity() {
    private val graph by lazy { HomeActivity.graphFor(this) }
    private lateinit var page: DataPage
    private lateinit var rows: LinearLayout
    private var refreshJob: Job? = null
    private val changing = mutableSetOf<Long>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        page = DataPage(this, R.string.recycle_bin_title)
        page.body.addView(page.label(getString(R.string.recycle_bin_description)).apply {
            setPadding(page.dp(4), 0, page.dp(4), page.dp(12))
        })
        rows = page.column()
        page.body.addView(rows)
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    private fun refresh() {
        refreshJob?.cancel()
        refreshJob = lifecycleScope.launch {
            val deleted = try {
                withContext(Dispatchers.IO) { graph.recycleBin.list() }
            } catch (_: SQLiteException) {
                rows.removeAllViews()
                rows.addView(page.empty(R.string.data_read_error).apply {
                    addView(page.button(R.string.today_retry) { refresh() })
                })
                return@launch
            }
            rows.removeAllViews()
            if (deleted.isEmpty()) rows.addView(page.empty(R.string.recycle_bin_empty))
            deleted.forEach { item -> rows.addView(itemCard(item)) }
        }
    }

    private fun itemCard(item: Item): View = page.card().apply {
        addView(page.label(item.title, heading = true))
        addView(page.label(getString(R.string.recycle_bin_type, typeLabel(item.type))))
        addView(page.label(getString(R.string.recycle_bin_deleted_at, formatDate(item.deletedAt))))
        addView(page.label(getString(R.string.recycle_bin_source, sourceLabel(item))))
        addView(page.label(getString(R.string.recycle_bin_summary, summary(item))))
        addView(page.actions(
            page.button(R.string.recycle_bin_delete_permanently, danger = true) {
                if (item.id !in changing) confirmPurge(item)
            }.apply { tag = "recycle-bin-purge-${item.id}" },
            page.button(R.string.recycle_bin_restore) { restore(item.id) }.apply {
                tag = "recycle-bin-restore-${item.id}"
            }
        ))
    }

    private fun typeLabel(type: ItemType): String = getString(when (type) {
        ItemType.SCHEDULE -> R.string.recycle_bin_type_schedule
        ItemType.TASK -> R.string.recycle_bin_type_task
        ItemType.MEMO -> R.string.recycle_bin_type_memo
    })

    private fun sourceLabel(item: Item): String {
        val app = item.sourceApp?.trim()?.takeIf(String::isNotEmpty)
        val sender = item.sourceSender?.trim()?.takeIf(String::isNotEmpty)
        return when {
            app != null && sender != null -> getString(R.string.recycle_bin_source_notification_sender, app, sender)
            app != null -> getString(R.string.recycle_bin_source_notification_app, app)
            item.aiCreated -> getString(R.string.recycle_bin_source_ai)
            else -> getString(R.string.recycle_bin_source_user)
        }
    }

    private fun summary(item: Item): String {
        val content = item.content.orEmpty().replace(Regex("\\s+"), " ").trim()
        if (content.isNotEmpty()) return content.take(MAX_SUMMARY_LENGTH)
        val due = item.dueAt?.takeIf(String::isNotBlank)
        return due?.let { getString(R.string.recycle_bin_summary_due, formatDate(it)) }
            ?: getString(R.string.recycle_bin_summary_empty)
    }

    private fun formatDate(value: String?): String {
        if (value.isNullOrBlank()) return getString(R.string.recycle_bin_unknown_date)
        return runCatching {
            val locale = resources.configuration.locales[0] ?: Locale.getDefault()
            DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM)
                .withLocale(locale)
                .withZone(ZoneId.systemDefault())
                .format(Instant.parse(value))
        }.getOrElse { value }
    }

    private fun restore(id: Long) {
        if (!changing.add(id)) return
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                val restored = runCatching { graph.recycleBin.restore(id, System.currentTimeMillis()) }.getOrDefault(false)
                if (!restored) return@withContext false to false
                restored to runCatching { ReminderScheduler(applicationContext).reconcile(id) }.isSuccess
            }
            val message = when {
                !result.first -> R.string.recycle_bin_action_failed
                result.second -> R.string.recycle_bin_restore_success
                else -> R.string.recycle_bin_restore_reminder_pending
            }
            Toast.makeText(
                this@RecycleBinActivity,
                getString(message),
                Toast.LENGTH_SHORT
            ).show()
            changing.remove(id)
            refresh()
        }
    }

    private fun confirmPurge(item: Item) {
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.recycle_bin_purge_confirmation_title)
            .setMessage(getString(R.string.recycle_bin_purge_confirmation_message, item.title))
            .setNegativeButton(R.string.recycle_bin_cancel, null)
            .setPositiveButton(R.string.recycle_bin_delete_permanently) { _, _ -> purge(item.id) }
            .show()
    }

    private fun purge(id: Long) {
        if (!changing.add(id)) return
        lifecycleScope.launch {
            val purged = runCatching { withContext(Dispatchers.IO) { graph.recycleBin.purge(id) } }
                .getOrElse { false }
            Toast.makeText(
                this@RecycleBinActivity,
                getString(if (purged) R.string.recycle_bin_purge_success else R.string.recycle_bin_action_failed),
                Toast.LENGTH_SHORT
            ).show()
            changing.remove(id)
            refresh()
        }
    }

    private companion object {
        const val MAX_SUMMARY_LENGTH = 240
    }
}
