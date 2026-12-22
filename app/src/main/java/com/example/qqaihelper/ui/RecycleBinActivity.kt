package com.example.qqaihelper.ui

import android.os.Bundle
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.lifecycle.lifecycleScope
import com.example.qqaihelper.BaseActivity
import com.example.qqaihelper.HomeActivity
import com.example.qqaihelper.R
import com.example.qqaihelper.data.Item
import com.example.qqaihelper.data.ItemType
import com.example.qqaihelper.reminder.ReminderScheduler
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** User-facing list of soft-deleted schedule items. */
class RecycleBinActivity : BaseActivity() {
    private val graph by lazy { HomeActivity.graphFor(this) }
    private lateinit var rows: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        title = getString(R.string.recycle_bin_title)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, 0, 0, dp(20))
        }
        root.addView(MaterialToolbar(this).apply {
            title = getString(R.string.recycle_bin_title)
            navigationIcon = androidx.appcompat.content.res.AppCompatResources.getDrawable(
                this@RecycleBinActivity,
                R.drawable.ic_arrow_back
            )
            setNavigationOnClickListener { finish() }
        })
        root.addView(TextView(this).apply {
            setText(R.string.recycle_bin_description)
            textSize = 14f
            setTextColor(resolveColor(com.google.android.material.R.attr.colorOnSurfaceVariant))
            setPadding(dp(20), dp(4), dp(20), dp(16))
        })
        rows = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), 0, dp(20), 0)
        }
        root.addView(ScrollView(this).apply { addView(rows) }, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(root)
    }

    override fun onResume() {
        super.onResume()
        if (::rows.isInitialized) refresh()
    }

    private fun refresh() {
        lifecycleScope.launch {
            val deleted = withContext(Dispatchers.IO) { graph.recycleBin.list() }
            rows.removeAllViews()
            if (deleted.isEmpty()) {
                rows.addView(TextView(this@RecycleBinActivity).apply {
                    setText(R.string.recycle_bin_empty)
                    setPadding(0, dp(28), 0, dp(16))
                    textSize = 16f
                    setTextColor(resolveColor(com.google.android.material.R.attr.colorOnSurfaceVariant))
                })
                return@launch
            }
            deleted.forEach { item -> rows.addView(itemCard(item)) }
        }
    }

    private fun itemCard(item: Item): View {
        val card = MaterialCardView(this).apply {
            radius = dp(16).toFloat()
            cardElevation = 0f
            setCardBackgroundColor(resolveColor(com.google.android.material.R.attr.colorSurfaceContainerLow))
        }
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(14), dp(16), dp(14))
        }
        content.addView(TextView(this).apply {
            text = item.title
            textSize = 18f
            setTextColor(resolveColor(com.google.android.material.R.attr.colorOnSurface))
            setTypeface(typeface, android.graphics.Typeface.BOLD)
        })
        content.addView(detailLine(getString(R.string.recycle_bin_type, typeLabel(item.type))))
        content.addView(detailLine(getString(R.string.recycle_bin_deleted_at, formatDate(item.deletedAt))))
        content.addView(detailLine(getString(R.string.recycle_bin_source, sourceLabel(item))))
        content.addView(detailLine(getString(R.string.recycle_bin_summary, summary(item))))

        val actions = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(10), 0, 0)
        }
        actions.addView(MaterialButton(this).apply {
            text = getString(R.string.recycle_bin_restore)
            tag = "recycle-bin-restore-${item.id}"
            setOnClickListener { restore(item.id) }
        }, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dp(6) })
        actions.addView(MaterialButton(this).apply {
            text = getString(R.string.recycle_bin_delete_permanently)
            tag = "recycle-bin-purge-${item.id}"
            setOnClickListener { confirmPurge(item) }
        }, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(6) })
        content.addView(actions)
        card.addView(content)
        return card.apply {
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(10) }
        }
    }

    private fun detailLine(value: String) = TextView(this).apply {
        text = value
        textSize = 14f
        setPadding(0, dp(4), 0, 0)
        setTextColor(resolveColor(com.google.android.material.R.attr.colorOnSurfaceVariant))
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
        lifecycleScope.launch {
            val purged = runCatching { withContext(Dispatchers.IO) { graph.recycleBin.purge(id) } }
                .getOrElse { false }
            Toast.makeText(
                this@RecycleBinActivity,
                getString(if (purged) R.string.recycle_bin_purge_success else R.string.recycle_bin_action_failed),
                Toast.LENGTH_SHORT
            ).show()
            refresh()
        }
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private fun resolveColor(attribute: Int): Int {
        val typed = obtainStyledAttributes(intArrayOf(attribute))
        return try { typed.getColor(0, 0) } finally { typed.recycle() }
    }

    private companion object {
        const val MAX_SUMMARY_LENGTH = 240
    }
}
