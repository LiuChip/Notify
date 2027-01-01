package com.example.qqaihelper.ui

import android.database.sqlite.SQLiteException
import android.os.Bundle
import android.view.Gravity
import android.widget.ArrayAdapter
import android.widget.LinearLayout
import android.widget.Spinner
import android.widget.Toast
import androidx.lifecycle.lifecycleScope
import com.example.qqaihelper.BaseActivity
import com.example.qqaihelper.HomeActivity
import com.example.qqaihelper.R
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Local, bounded model-call statistics. Prompts, replies, and credentials are never stored here. */
class ModelUsageActivity : BaseActivity() {
    private val graph by lazy { HomeActivity.graphFor(this) }
    private lateinit var page: DataPage
    private lateinit var clear: MaterialButton
    private lateinit var period: Spinner
    private lateinit var model: Spinner
    private lateinit var purpose: Spinner
    private lateinit var rows: LinearLayout
    private var filterOptionsReady = false
    private var refreshJob: Job? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        page = DataPage(this, R.string.model_usage_title)
        page.body.addView(page.label(getString(R.string.model_usage_description)).apply {
            setPadding(page.dp(4), 0, page.dp(4), page.dp(12))
        })
        val filters = page.card()
        period = addFilter(filters, R.string.model_usage_period, R.id.modelUsagePeriod)
        model = addFilter(filters, R.string.model_usage_model, R.id.modelUsageModel)
        purpose = addFilter(filters, R.string.model_usage_purpose, R.id.modelUsagePurpose)
        page.body.addView(filters)
        rows = page.column().apply { id = R.id.modelUsageRows }
        page.body.addView(rows)
        clear = page.button(R.string.model_usage_clear, danger = true) { confirmClear() }.apply {
            id = R.id.modelUsageClear
            isEnabled = false
        }
        page.body.addView(clear)
        installPeriodOptions()
        loadFilters()
    }

    private fun loadFilters() {
        lifecycleScope.launch {
            val filters = try {
                withContext(Dispatchers.IO) {
                    graph.modelUsage.cleanup(graph.clock.now())
                    graph.modelUsage.filters()
                }
            } catch (_: SQLiteException) {
                showReadError(::loadFilters)
                return@launch
            }
            installOptions(model, listOf(getString(R.string.model_usage_all_models)) + filters.models)
            installOptions(purpose, listOf(getString(R.string.model_usage_all_purposes)) + filters.purposes)
            filterOptionsReady = true
            clear.isEnabled = true
            refresh()
        }
    }

    private fun addFilter(parent: LinearLayout, label: Int, spinnerId: Int): Spinner {
        val config = resources.configuration
        val inline = config.screenWidthDp >= 360 && config.fontScale <= 1.15f
        val row = page.column().apply {
            if (inline) orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, page.dp(2), 0, page.dp(2))
        }
        val caption = page.label(getString(label)).apply { labelFor = spinnerId }
        val selector = Spinner(this).apply {
            id = spinnerId
            minimumHeight = page.dp(48)
            setPopupBackgroundResource(R.drawable.notify_card_surface)
        }
        if (inline) {
            row.addView(caption, LinearLayout.LayoutParams(0, -2, 1f))
            row.addView(selector, LinearLayout.LayoutParams(0, -2, 2f))
        } else {
            row.addView(caption)
            row.addView(selector)
        }
        parent.addView(row)
        return selector
    }

    private fun showReadError(retry: () -> Unit) {
        rows.removeAllViews()
        rows.addView(page.empty(R.string.data_read_error).apply {
            addView(page.button(R.string.today_retry, action = retry))
        })
    }

    private fun installPeriodOptions() {
        installOptions(period, listOf(
            getString(R.string.model_usage_all_period),
            getString(R.string.model_usage_7_days),
            getString(R.string.model_usage_30_days),
            getString(R.string.model_usage_90_days),
        ))
        period.onItemSelectedListener = selectionListener { refresh() }
    }

    private fun installOptions(spinner: Spinner, options: List<String>) {
        spinner.adapter = ArrayAdapter(this, R.layout.model_usage_option, options).also {
            it.setDropDownViewResource(R.layout.model_usage_option)
        }
        if (spinner !== period) spinner.onItemSelectedListener = selectionListener { refresh() }
    }

    private fun selectionListener(onSelected: () -> Unit) = object : android.widget.AdapterView.OnItemSelectedListener {
        override fun onItemSelected(parent: android.widget.AdapterView<*>?, view: android.view.View?, position: Int, id: Long) {
            if (filterOptionsReady) onSelected()
        }
        override fun onNothingSelected(parent: android.widget.AdapterView<*>?) = Unit
    }

    private fun refresh() {
        if (!filterOptionsReady) return
        refreshJob?.cancel()
        refreshJob = lifecycleScope.launch {
            val now = graph.clock.now()
            val from = when (period.selectedItemPosition) {
                1 -> now - 7L * DAY_MS
                2 -> now - 30L * DAY_MS
                3 -> now - 90L * DAY_MS
                else -> null
            }
            val selectedModel = model.selectedItem?.toString()?.takeIf { model.selectedItemPosition > 0 }
            val selectedPurpose = purpose.selectedItem?.toString()?.takeIf { purpose.selectedItemPosition > 0 }
            val summaries = try {
                withContext(Dispatchers.IO) {
                    graph.modelUsage.summaries(from = from, until = if (from == null) null else now + 1,
                        model = selectedModel, purpose = selectedPurpose)
                }
            } catch (_: SQLiteException) {
                showReadError(::refresh)
                return@launch
            }
            rows.removeAllViews()
            if (summaries.isEmpty()) {
                rows.addView(page.empty(R.string.model_usage_empty))
            } else {
                summaries.forEach { summary ->
                    val content = page.card()
                    val provider = when (summary.provider) {
                        "local" -> getString(R.string.model_usage_provider_local)
                        "cloud" -> getString(R.string.model_usage_provider_cloud)
                        else -> summary.provider
                    }
                    content.addView(page.label("${summary.model} · ${summary.purpose}", heading = true))
                    content.addView(page.label(getString(R.string.model_usage_counts, provider, summary.calls,
                        summary.successes, summary.failures)))
                    content.addView(page.label(buildString {
                        val total = summary.totalTokens
                        append(when {
                            total == null -> getString(R.string.model_usage_tokens_unknown)
                            summary.tokenReportedCalls < summary.calls -> getString(
                                R.string.model_usage_tokens_partial, total, summary.tokenReportedCalls, summary.calls,
                            )
                            else -> getString(R.string.model_usage_tokens_all, total, summary.tokenReportedCalls)
                        })
                        summary.promptTokens?.let {
                            append('\n').append(getString(R.string.model_usage_input, it,
                                summary.promptReportedCalls, summary.calls))
                        }
                        summary.completionTokens?.let {
                            append('\n').append(getString(R.string.model_usage_output, it,
                                summary.completionReportedCalls, summary.calls))
                        }
                    }))
                    rows.addView(content)
                }
            }
        }
    }

    private fun confirmClear() {
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.model_usage_clear)
            .setMessage(R.string.model_usage_clear_confirm)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.model_usage_clear) { _, _ ->
                lifecycleScope.launch {
                    clear.isEnabled = false
                    try {
                        withContext(Dispatchers.IO) { graph.modelUsage.clear() }
                    } catch (_: SQLiteException) {
                        Toast.makeText(this@ModelUsageActivity, R.string.data_save_error, Toast.LENGTH_LONG).show()
                        return@launch
                    } finally {
                        clear.isEnabled = true
                    }
                    installOptions(model, listOf(getString(R.string.model_usage_all_models)))
                    installOptions(purpose, listOf(getString(R.string.model_usage_all_purposes)))
                    refresh()
                }
            }
            .show()
    }

    private companion object { const val DAY_MS = 86_400_000L }
}
