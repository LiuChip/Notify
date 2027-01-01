package com.example.qqaihelper.ui

import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import com.example.qqaihelper.BaseActivity
import com.example.qqaihelper.HomeActivity
import com.example.qqaihelper.R
import com.example.qqaihelper.data.CaptureRule
import com.example.qqaihelper.security.AppAccess
import com.example.qqaihelper.security.CapabilityPolicy
import com.example.qqaihelper.security.SystemAccess
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.switchmaterial.SwitchMaterial
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Pausing capture keeps individual sources and filters intact. */
class RulesActivity : BaseActivity() {
    private val rules by lazy { HomeActivity.graphFor(this).captureRules }
    private val access by lazy { CapabilityPolicy.android(this) }
    private lateinit var rows: LinearLayout
    private lateinit var listen: SwitchMaterial
    private var loadJob: Job? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_capture_rules)
        title = getString(R.string.capture_rules_title)
        findViewById<MaterialToolbar>(R.id.captureRulesToolbar).setNavigationOnClickListener { finish() }
        rows = findViewById(R.id.captureRulesRows)
        findViewById<View>(R.id.captureRulesAdd).setOnClickListener { showAppPicker() }
        findViewById<View>(R.id.captureGrantAccess).setOnClickListener {
            startActivity(Intent(this, PermissionCenterActivity::class.java))
        }
        listen = findViewById(R.id.captureListenEnabled)
        findViewById<View>(R.id.captureListenRow).setOnClickListener { listen.performClick() }
        listen.setOnClickListener {
            if (!listen.isChecked) {
                saveListening(false)
            } else {
                listen.isChecked = false
                MaterialAlertDialogBuilder(this)
                    .setTitle(R.string.capture_rules_restore)
                    .setMessage(R.string.capture_rules_resume)
                    .setNegativeButton(android.R.string.cancel, null)
                    .setPositiveButton(R.string.permission_enable) { _, _ -> saveListening(true) }
                    .show()
            }
        }
    }

    override fun onResume() {
        super.onResume()
        renderListening()
        refresh()
    }

    private fun saveListening(enabled: Boolean) {
        getSharedPreferences("app_settings", MODE_PRIVATE).edit().putBoolean("service_enabled", enabled).apply()
        renderListening()
    }

    private fun renderListening() {
        val allowed = access.system(SystemAccess.LISTENER)
        listen.isChecked = access.app(AppAccess.NOTIFICATION_CAPTURE)
        findViewById<TextView>(R.id.captureListenStatus).setText(when {
            !listen.isChecked -> R.string.capture_rules_off
            !allowed -> R.string.capture_rules_need_access
            else -> R.string.capture_rules_active
        })
        findViewById<View>(R.id.captureGrantAccess).isVisible = listen.isChecked && !allowed
    }

    private fun refresh() {
        loadJob?.cancel()
        loadJob = lifecycleScope.launch {
            val sources = withContext(Dispatchers.IO) {
                rules.listAll().map { it to sourceLabel(it.packageName) }
            }
            findViewById<View>(R.id.captureRulesEmpty).isVisible = sources.isEmpty()
            rows.removeAllViews()
            sources.forEach { (rule, label) -> append(rule, label) }
        }
    }

    private fun sourceLabel(source: String): String = try {
        packageManager.getApplicationLabel(packageManager.getApplicationInfo(source, 0)).toString()
    } catch (_: PackageManager.NameNotFoundException) {
        source
    } catch (_: SecurityException) {
        source
    }

    private fun append(rule: CaptureRule, label: String) {
        val row = layoutInflater.inflate(R.layout.row_capture_rule, rows, false)
        row.findViewById<TextView>(R.id.captureSourceLabel).text = label
        row.findViewById<TextView>(R.id.captureSourcePackage).apply {
            isVisible = label != rule.packageName
            text = rule.packageName
        }
        val generic = getString(if (rule.genericRuleEnabled) R.string.capture_rules_filter_on else R.string.capture_rules_filter_off)
        row.findViewById<TextView>(R.id.captureSourceFilter).text =
            if (rule.keywords.isEmpty() && !rule.genericRuleEnabled) getString(R.string.capture_rule_no_filters)
            else getString(R.string.capture_rule_filters_summary, rule.keywords.size, generic)
        row.findViewById<View>(R.id.captureSourceEdit).apply {
            contentDescription = "${getString(R.string.capture_rule_edit)} ${rule.packageName}"
            setOnClickListener {
                RuleEditorDialog.show(this@RulesActivity, lifecycleScope, label, rule.packageName, null) { refresh() }
            }
        }
        val toggle = row.findViewById<SwitchMaterial>(R.id.captureSourceEnabled)
        toggle.isChecked = rule.enabled
        toggle.contentDescription = "${getString(R.string.capture_rule_status_enabled)} $label"
        toggle.setOnCheckedChangeListener { _, checked ->
            toggle.isEnabled = false
            lifecycleScope.launch {
                // The editor may have changed filters since this row was bound.
                withContext(Dispatchers.IO) { rules.setEnabled(rule.packageName, checked) }
                refresh()
            }
        }
        row.findViewById<View>(R.id.captureSourceRow).setOnClickListener {
            if (toggle.isEnabled) toggle.performClick()
        }
        rows.addView(row)
    }

    private fun showAppPicker() {
        AppPickerDialog(
            this,
            mode = AppPickerDialog.Mode.RULE_SELECTION,
            onPackagesSelected = { selected ->
                lifecycleScope.launch {
                    withContext(Dispatchers.IO) { selected.forEach(rules::addDisabledIfAbsent) }
                    refresh()
                }
            }
        ).show()
    }
}
