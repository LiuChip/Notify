package com.example.qqaihelper.ui

import android.os.Bundle
import android.view.Gravity
import android.widget.ArrayAdapter
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.lifecycleScope
import com.example.qqaihelper.BaseActivity
import com.example.qqaihelper.HomeActivity
import com.example.qqaihelper.R
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.card.MaterialCardView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Local, bounded model-call statistics. Prompts, replies, and credentials are never stored here. */
class ModelUsageActivity : BaseActivity() {
    private val graph by lazy { HomeActivity.graphFor(this) }
    private lateinit var period: Spinner
    private lateinit var model: Spinner
    private lateinit var purpose: Spinner
    private lateinit var rows: LinearLayout
    private var filterOptionsReady = false
    private var refreshJob: Job? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        title = getString(R.string.model_usage_title)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            ViewCompat.setOnApplyWindowInsetsListener(this) { view, insets ->
                val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
                view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
                insets
            }
        }
        root.addView(MaterialToolbar(this).apply {
            title = getString(R.string.model_usage_title)
            navigationIcon = androidx.appcompat.content.res.AppCompatResources.getDrawable(
                this@ModelUsageActivity, R.drawable.ic_arrow_back,
            )
            navigationContentDescription = getString(androidx.appcompat.R.string.abc_action_bar_up_description)
            setNavigationOnClickListener { finish() }
        })
        val body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(ScrollView(this).apply { addView(body) }, LinearLayout.LayoutParams(-1, 0, 1f))
        body.addView(text(R.string.model_usage_description, 14f).apply {
            setPadding(dp(20), dp(4), dp(20), dp(12))
        })

        val filters = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), 0, dp(20), dp(8))
        }
        period = addFilter(filters, R.string.model_usage_period)
        model = addFilter(filters, R.string.model_usage_model)
        purpose = addFilter(filters, R.string.model_usage_purpose)
        body.addView(filters)

        val actions = LinearLayout(this).apply {
            gravity = Gravity.END
            setPadding(dp(20), 0, dp(20), dp(8))
        }
        actions.addView(com.google.android.material.button.MaterialButton(this).apply {
            id = R.id.modelUsageClear
            setText(R.string.model_usage_clear)
            setOnClickListener { confirmClear() }
        })
        body.addView(actions)
        rows = LinearLayout(this).apply {
            id = R.id.modelUsageRows
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), 0, dp(20), 0)
        }
        body.addView(rows)
        setContentView(root)

        installPeriodOptions()
        lifecycleScope.launch {
            val filters = withContext(Dispatchers.IO) {
                graph.modelUsage.cleanup(graph.clock.now())
                graph.modelUsage.filters()
            }
            installOptions(model, listOf(getString(R.string.model_usage_all_models)) + filters.models)
            installOptions(purpose, listOf(getString(R.string.model_usage_all_purposes)) + filters.purposes)
            filterOptionsReady = true
            refresh()
        }
    }

    private fun addFilter(parent: LinearLayout, label: Int): Spinner {
        val id = when (label) {
            R.string.model_usage_period -> R.id.modelUsagePeriod
            R.string.model_usage_model -> R.id.modelUsageModel
            else -> R.id.modelUsagePurpose
        }
        parent.addView(text(label, 14f).apply {
            labelFor = id
            setPadding(0, dp(8), 0, dp(2))
        })
        return Spinner(this).apply { this.id = id }.also { parent.addView(it) }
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
        spinner.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_item, options).also {
            it.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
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
                val summaries = withContext(Dispatchers.IO) {
                    graph.modelUsage.summaries(from = from, until = if (from == null) null else now + 1,
                        model = selectedModel, purpose = selectedPurpose)
                }
                rows.removeAllViews()
                if (summaries.isEmpty()) {
                    rows.addView(text(R.string.model_usage_empty, 15f).apply { setPadding(0, dp(24), 0, dp(12)) })
                } else {
                    summaries.forEach { summary ->
                        val card = MaterialCardView(this@ModelUsageActivity).apply {
                            radius = dp(16).toFloat()
                            cardElevation = 0f
                            setCardBackgroundColor(resolveColor(com.google.android.material.R.attr.colorSurfaceContainerLow))
                        }
                        val content = LinearLayout(this@ModelUsageActivity).apply {
                            orientation = LinearLayout.VERTICAL
                            setPadding(dp(16), dp(12), dp(16), dp(12))
                        }
                        val provider = when (summary.provider) {
                            "local" -> getString(R.string.model_usage_provider_local)
                            "cloud" -> getString(R.string.model_usage_provider_cloud)
                            else -> summary.provider
                        }
                        content.addView(TextView(this@ModelUsageActivity).apply {
                            text = "${summary.model} · ${summary.purpose}"
                            textSize = 16f
                            setTextColor(resolveColor(com.google.android.material.R.attr.colorOnSurface))
                        })
                        content.addView(TextView(this@ModelUsageActivity).apply {
                            text = getString(R.string.model_usage_counts, provider, summary.calls,
                                summary.successes, summary.failures)
                            textSize = 14f
                            setTextColor(resolveColor(com.google.android.material.R.attr.colorOnSurfaceVariant))
                        })
                        content.addView(TextView(this@ModelUsageActivity).apply {
                            text = buildString {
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
                            }
                            textSize = 14f
                            setTextColor(resolveColor(com.google.android.material.R.attr.colorOnSurfaceVariant))
                        })
                        card.addView(content)
                        rows.addView(card, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(10) })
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
                    withContext(Dispatchers.IO) { graph.modelUsage.clear() }
                    installOptions(model, listOf(getString(R.string.model_usage_all_models)))
                    installOptions(purpose, listOf(getString(R.string.model_usage_all_purposes)))
                    refresh()
                }
            }
            .show()
    }

    private fun text(resource: Int, size: Float) = TextView(this).apply {
        setText(resource)
        textSize = size
        setTextColor(resolveColor(com.google.android.material.R.attr.colorOnSurfaceVariant))
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private fun resolveColor(attribute: Int): Int {
        val typed = obtainStyledAttributes(intArrayOf(attribute))
        return try { typed.getColor(0, 0) } finally { typed.recycle() }
    }

    private companion object { const val DAY_MS = 86_400_000L }
}
