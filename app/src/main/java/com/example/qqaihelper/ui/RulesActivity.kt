package com.example.qqaihelper.ui

import android.os.Bundle
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.lifecycle.lifecycleScope
import com.example.qqaihelper.BaseActivity
import com.example.qqaihelper.HomeActivity
import com.example.qqaihelper.MainActivity
import com.example.qqaihelper.R
import com.example.qqaihelper.data.CaptureRule
import com.example.qqaihelper.data.KeywordMode
import com.google.android.material.button.MaterialButton
import com.google.android.material.switchmaterial.SwitchMaterial
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Settings-facing management of persisted capture rules, separate from capture enablement. */
class RulesActivity : BaseActivity() {
    private val rules by lazy { HomeActivity.graphFor(this).captureRules }
    private lateinit var rows: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        title = getString(R.string.capture_rules_title)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val inset = (16 * resources.displayMetrics.density).toInt()
            setPadding(inset, inset, inset, inset)
        }
        root.addView(TextView(this).apply {
            setText(R.string.capture_rules_title)
            textSize = 24f
            androidx.core.view.ViewCompat.setAccessibilityHeading(this, true)
        })
        root.addView(MaterialButton(this).apply {
            setText(R.string.capture_rules_add)
            setOnClickListener { showAppPicker() }
        })
        rows = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(ScrollView(this).apply { addView(rows) }, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(root)
        refresh()
    }

    override fun onResume() {
        super.onResume()
        if (::rows.isInitialized) refresh()
    }

    private fun refresh() {
        lifecycleScope.launch {
            val entries = withContext(Dispatchers.IO) { rules.listAll() }
            rows.removeAllViews()
            if (entries.isEmpty()) rows.addView(TextView(this@RulesActivity).apply {
                setText(R.string.capture_rules_empty)
            })
            entries.forEach { rule -> append(rule) }
        }
    }

    private fun append(rule: CaptureRule) {
        val pm = packageManager
        val label = try {
            val info = pm.getApplicationInfo(rule.packageName, 0)
            pm.getApplicationLabel(info).toString()
        } catch (_: Exception) {
            rule.packageName
        }
        val name = TextView(this).apply {
            text = "$label\n${rule.packageName}"
            textSize = 16f
            setPadding(0, 16, 0, 4)
        }
        rows.addView(name)
        rows.addView(TextView(this).apply {
            setText(if (rule.enabled) R.string.capture_rule_status_enabled else R.string.capture_rule_status_disabled)
        })
        val generic = getString(if (rule.genericRuleEnabled) android.R.string.yes else android.R.string.no)
        rows.addView(TextView(this).apply {
            text = if (rule.keywords.isEmpty() && !rule.genericRuleEnabled) {
                getString(R.string.capture_rule_no_filters)
            } else getString(R.string.capture_rule_filters_summary, rule.keywords.size, generic)
        })
        rows.addView(MaterialButton(this).apply {
            setText(R.string.capture_rule_edit)
            contentDescription = "${getString(R.string.capture_rule_edit)} ${rule.packageName}"
            setOnClickListener {
                RuleEditorDialog.show(this@RulesActivity, label, rule.packageName) { refresh() }
            }
        })
        rows.addView(SwitchMaterial(this).apply {
            setText(R.string.capture_rule_status_enabled)
            isChecked = rule.enabled
            contentDescription = "${getString(R.string.capture_rule_status_enabled)} $label"
            setOnCheckedChangeListener { _, checked ->
                isEnabled = false
                lifecycleScope.launch {
                    withContext(Dispatchers.IO) {
                        rules.save(rule.copy(enabled = checked))
                    }
                    refresh()
                }
            }
        })
    }

    private fun showAppPicker() {
        AppPickerDialog(
            this,
            mode = AppPickerDialog.Mode.RULE_SELECTION,
            onPackagesSelected = { selected ->
                lifecycleScope.launch {
                    withContext(Dispatchers.IO) {
                        selected.forEach { packageName ->
                            if (rules.get(packageName) == null) {
                                rules.save(CaptureRule(packageName, false, emptyList(), KeywordMode.OR, false, null))
                            }
                        }
                    }
                    refresh()
                }
            }
        ).show()
    }
}
