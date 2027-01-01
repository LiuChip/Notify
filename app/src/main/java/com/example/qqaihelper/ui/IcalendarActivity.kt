package com.example.qqaihelper.ui

import android.content.ActivityNotFoundException
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.LinearLayout
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.core.view.isVisible
import com.example.qqaihelper.BaseActivity
import com.example.qqaihelper.R
import com.example.qqaihelper.data.IcalendarExchange
import com.example.qqaihelper.data.IcalendarRepository
import com.example.qqaihelper.data.IcalendarRepository.State
import com.google.android.material.button.MaterialButton
import com.google.android.material.checkbox.MaterialCheckBox
import com.google.android.material.dialog.MaterialAlertDialogBuilder

/** SAF-only .ics exchange. Inspecting and changing selections never writes a schedule. */
class IcalendarActivity : BaseActivity() {
    private val model: IcalendarViewModel by viewModels()
    private lateinit var page: DataPage
    private lateinit var status: LinearLayout
    private lateinit var rows: LinearLayout
    private lateinit var importButton: MaterialButton
    private lateinit var exportButton: MaterialButton
    private lateinit var confirm: MaterialButton
    private var shown: IcalendarRepository.Preview? = null

    private val openCalendar = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) model.inspect(uri)
    }
    private val createCalendar = registerForActivityResult(ActivityResultContracts.CreateDocument("text/calendar")) {
        model.write(it)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        page = DataPage(this, R.string.ical_title)
        importButton = page.button(R.string.ical_import, primary = true) {
            launchPicker { openCalendar.launch(arrayOf("text/calendar", "text/plain", "application/octet-stream")) }
        }.apply { id = R.id.icalImport }
        exportButton = page.button(R.string.ical_export) {
            model.prepareExport()
        }.apply { id = R.id.icalExport }
        page.body.addView(page.card().apply {
            addView(importButton)
            addView(exportButton)
        })
        status = page.column()
        rows = page.column().apply { id = R.id.icalPreview }
        page.body.addView(status)
        page.body.addView(rows)
        page.body.addView(page.label(getString(R.string.ical_limits)))
        confirm = page.button(R.string.ical_confirm_import, primary = true) {
            confirmImport()
        }.apply { id = R.id.icalConfirm }
        page.footer(confirm)
        model.screens.observe(this, ::render)
    }

    private fun launchPicker(launch: () -> Unit) {
        try {
            launch()
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(this, R.string.data_calendar_unavailable, Toast.LENGTH_LONG).show()
        }
    }

    private fun render(state: IcalendarViewModel.Screen) {
        importButton.isEnabled = !state.busy
        importButton.setText(if (state.preview == null) R.string.ical_import else R.string.data_calendar_choose_another)
        exportButton.isEnabled = !state.busy
        status.removeAllViews()
        val message = if (state.busy) R.string.data_calendar_busy else state.message
        if (message != null || state.retrySource != null || state.exportFailed) {
            status.addView(page.card().apply {
                if (message != null) addView(page.label(getString(message, *state.counts.toTypedArray())).apply {
                    accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
                })
                if (!state.busy) {
                    state.retrySource?.let { uri ->
                        addView(page.button(R.string.data_calendar_reopen) {
                            model.inspect(uri)
                        }.apply { id = R.id.icalRetry })
                    }
                    if (state.exportFailed) addView(page.button(R.string.data_calendar_retry_export) {
                        chooseDestination()
                    }.apply { id = R.id.icalExportRetry })
                }
            })
        }
        if (shown !== state.preview) {
            shown = state.preview
            rows.removeAllViews()
            state.preview?.let { showPreview(it, state.fileName) }
        }
        rows.isVisible = !state.busy
        updateConfirm()
        if (state.message != null || state.busy) page.scroll.scrollTo(0, 0)
        state.exportedUri?.let { setResult(RESULT_OK, Intent().setData(it)) }
        if (model.consumeDestinationRequest()) chooseDestination()
    }

    private fun chooseDestination() = launchPicker { createCalendar.launch("Notify.ics") }

    private fun showPreview(preview: IcalendarRepository.Preview, fileName: String?) {
        val entries = preview.rows
        rows.addView(page.card().apply {
            addView(page.label(getString(R.string.ical_preview), heading = true))
            if (!fileName.isNullOrBlank()) addView(page.label(fileName))
            if (entries.isNotEmpty()) {
                addView(page.label(getString(R.string.ical_preview_counts, entries.size,
                    entries.count { it.state == State.NEW }, entries.count { it.state == State.CONFLICT },
                    entries.count { it.state == State.DUPLICATE })))
            } else addView(page.label(getString(R.string.ical_empty)))
            if (preview.skipped > 0) addView(page.label(getString(R.string.ical_skipped, preview.skipped)))
        })
        entries.forEachIndexed { index, row ->
            val checkbox = MaterialCheckBox(this).apply {
                tag = "ical-choice-$index"
                text = row.event.title
                textSize = 16f
                minHeight = page.dp(48)
                setTextColor(getColor(if (row.state == State.DUPLICATE) R.color.notify_muted else R.color.notify_ink))
                isEnabled = row.state != State.DUPLICATE
                isChecked = index in model.selected
                setOnCheckedChangeListener { _, checked ->
                    model.select(index, checked)
                    updateConfirm()
                }
            }
            rows.addView(page.card().apply {
                addView(checkbox)
                addView(page.label(eventTime(row.event)))
                if (row.state != State.NEW) {
                    val label = if (row.state == State.DUPLICATE) R.string.ical_duplicate else R.string.data_calendar_conflict
                    addView(page.label(getString(label)).apply {
                        if (row.state == State.CONFLICT) setTextColor(page.errorColor)
                    })
                }
                if (checkbox.isEnabled) setOnClickListener { checkbox.performClick() }
            })
        }
    }

    private fun eventTime(event: IcalendarExchange.Candidate): String {
        val locale = resources.configuration.locales[0]
        val start = formatDataTime(event.startAt, locale, event.allDay)
        val end = event.endAt?.let { formatDataTime(it, locale, event.allDay) } ?: getString(R.string.ical_no_end)
        return when {
            !event.allDay -> "$start – $end"
            start == end -> getString(R.string.data_calendar_all_day, start)
            else -> getString(R.string.data_calendar_all_day, "$start – $end")
        }
    }

    private fun updateConfirm() {
        val state = model.screens.value ?: return
        confirm.isVisible = !state.busy && !state.preview?.rows.isNullOrEmpty()
        confirm.text = getString(R.string.data_calendar_selected, model.selected.size)
        confirm.isEnabled = model.selected.isNotEmpty() && !state.busy && !state.stale
    }

    private fun confirmImport() {
        val preview = shown ?: return
        val conflicts = model.selected.count { preview.rows[it].state == State.CONFLICT }
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.ical_confirm_import)
            .setMessage(getString(R.string.data_calendar_commit, model.selected.size, conflicts))
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.ical_confirm_import) { _, _ -> model.commit() }
            .show()
    }
}
