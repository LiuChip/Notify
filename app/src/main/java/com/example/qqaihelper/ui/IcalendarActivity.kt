package com.example.qqaihelper.ui

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.lifecycleScope
import com.example.qqaihelper.BaseActivity
import com.example.qqaihelper.HomeActivity
import com.example.qqaihelper.R
import com.example.qqaihelper.data.IcalendarRepository
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.button.MaterialButton
import com.google.android.material.checkbox.MaterialCheckBox
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** SAF-only .ics exchange with explicit confirmation before database writes. */
class IcalendarActivity : BaseActivity() {
    private val graph by lazy { HomeActivity.graphFor(this) }
    private lateinit var content: LinearLayout
    private lateinit var importButton: MaterialButton
    private var pendingExport: IcalendarRepository.Export? = null

    private val openCalendar = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) inspect(uri)
    }
    private val createCalendar = registerForActivityResult(ActivityResultContracts.CreateDocument("text/calendar")) { uri ->
        if (uri != null) write(uri)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, 0, 0, dp(20))
        }
        root.addView(MaterialToolbar(this).apply {
            title = getString(R.string.ical_title)
            navigationIcon = androidx.appcompat.content.res.AppCompatResources.getDrawable(this@IcalendarActivity, R.drawable.ic_arrow_back)
            setNavigationOnClickListener { finish() }
        })
        content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(12), dp(20), dp(12))
        }
        root.addView(ScrollView(this).apply { addView(content) }, LinearLayout.LayoutParams(-1, 0, 1f))
        importButton = MaterialButton(this).apply {
            setText(R.string.ical_import)
            setOnClickListener { openCalendar.launch(arrayOf("text/calendar", "text/plain", "application/octet-stream")) }
        }
        root.addView(importButton, LinearLayout.LayoutParams(-1, -2).apply {
            setMargins(dp(20), dp(8), dp(20), dp(6))
        })
        root.addView(MaterialButton(this).apply {
            setText(R.string.ical_export)
            setOnClickListener { prepareExport() }
        }, LinearLayout.LayoutParams(-1, -2).apply {
            setMargins(dp(20), dp(0), dp(20), dp(12))
        })
        setContentView(root)
        content.addView(info(R.string.ical_limits))
    }

    private fun inspect(uri: Uri) {
        busy(true)
        lifecycleScope.launch {
            val result = runCatching {
                withContext(Dispatchers.IO) {
                    requireNotNull(contentResolver.openInputStream(uri)).use {
                        IcalendarRepository(graph.helper, graph.clock).preview(it)
                    }
                }
            }
            busy(false)
            result.onSuccess(::showPreview).onFailure {
                Toast.makeText(this@IcalendarActivity, R.string.ical_invalid, Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun showPreview(preview: IcalendarRepository.Preview) {
        content.removeAllViews()
        content.addView(info(R.string.ical_limits))
        if (preview.skipped > 0) content.addView(info(getString(R.string.ical_skipped, preview.skipped)))
        if (preview.rows.isEmpty()) {
            content.addView(info(R.string.ical_empty))
            return
        }
        val selected = mutableSetOf<Int>()
        preview.rows.forEachIndexed { index, row ->
            content.addView(MaterialCheckBox(this).apply {
                text = "${row.event.title}\n${row.event.startAt} · ${row.event.endAt ?: getString(R.string.ical_no_end)}"
                isChecked = row.state == IcalendarRepository.State.NEW
                isEnabled = row.state != IcalendarRepository.State.DUPLICATE
                when (row.state) {
                    IcalendarRepository.State.NEW -> selected += index
                    IcalendarRepository.State.DUPLICATE -> text = "$text\n${getString(R.string.ical_duplicate)}"
                    IcalendarRepository.State.CONFLICT -> text = "$text\n${getString(R.string.ical_conflict)}"
                }
                setOnCheckedChangeListener { _, checked ->
                    if (checked) selected += index else selected -= index
                }
            })
        }
        val newCount = preview.rows.count { it.state == IcalendarRepository.State.NEW }
        val duplicateCount = preview.rows.count { it.state == IcalendarRepository.State.DUPLICATE }
        val conflictCount = preview.rows.count { it.state == IcalendarRepository.State.CONFLICT }
        MaterialAlertDialogBuilder(this).setTitle(R.string.ical_preview)
            .setMessage(getString(R.string.ical_preview_counts, preview.rows.size, newCount, conflictCount, duplicateCount))
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.ical_confirm_import) { _, _ ->
                val accepted = selected.toSet()
                if (accepted.isEmpty()) return@setPositiveButton
                busy(true)
                lifecycleScope.launch {
                    val imported = runCatching { withContext(Dispatchers.IO) {
                        IcalendarRepository(graph.helper, graph.clock).commit(preview, accepted)
                    } }
                    busy(false)
                    imported.onSuccess {
                        Toast.makeText(this@IcalendarActivity, getString(R.string.ical_imported, it.size), Toast.LENGTH_LONG).show()
                        content.removeAllViews()
                        content.addView(info(R.string.ical_limits))
                    }.onFailure {
                        val message = if (it is IcalendarRepository.Changed) R.string.ical_changed else R.string.ical_invalid
                        Toast.makeText(this@IcalendarActivity, message, Toast.LENGTH_LONG).show()
                    }
                }
            }.show()
    }

    private fun prepareExport() {
        busy(true)
        lifecycleScope.launch {
            val result = runCatching { withContext(Dispatchers.IO) { IcalendarRepository(graph.helper, graph.clock).export() } }
            busy(false)
            result.onSuccess { export ->
                if (export.count == 0 && export.skipped == 0) {
                    Toast.makeText(this@IcalendarActivity, R.string.ical_empty, Toast.LENGTH_LONG).show()
                } else {
                    pendingExport = export
                    createCalendar.launch("Notify.ics")
                }
            }.onFailure { Toast.makeText(this@IcalendarActivity, R.string.ical_invalid, Toast.LENGTH_LONG).show() }
        }
    }

    private fun write(uri: Uri) {
        val export = pendingExport ?: return
        pendingExport = null
        lifecycleScope.launch {
            val result = runCatching {
                withContext(Dispatchers.IO) {
                    requireNotNull(contentResolver.openOutputStream(uri, "wt")).bufferedWriter(Charsets.UTF_8).use {
                        it.write(export.body)
                    }
                }
            }
            result.onSuccess {
                Toast.makeText(this@IcalendarActivity,
                    getString(R.string.ical_export_summary, export.count, export.skipped), Toast.LENGTH_LONG).show()
                setResult(RESULT_OK, Intent().setData(uri))
            }.onFailure { Toast.makeText(this@IcalendarActivity, R.string.ical_invalid, Toast.LENGTH_LONG).show() }
        }
    }

    private fun busy(value: Boolean) { importButton.isEnabled = !value }
    private fun info(text: String) = TextView(this).apply {
        setText(text)
        setPadding(dp(4), dp(8), dp(4), dp(12))
        setTextColor(resolveColor(com.google.android.material.R.attr.colorOnSurfaceVariant))
    }
    private fun info(resource: Int) = info(getString(resource))
    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()
    private fun resolveColor(attribute: Int): Int {
        val typed = obtainStyledAttributes(intArrayOf(attribute))
        return try { typed.getColor(0, 0) } finally { typed.recycle() }
    }
}
