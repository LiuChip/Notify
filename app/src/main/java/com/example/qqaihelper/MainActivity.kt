package com.example.qqaihelper

import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.os.Bundle
import android.text.InputType
import android.widget.*
import androidx.activity.OnBackPressedCallback
import androidx.lifecycle.lifecycleScope
import android.database.sqlite.SQLiteException
import java.text.NumberFormat
import java.time.LocalDate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.example.qqaihelper.data.KeywordMode
import com.example.qqaihelper.localllm.LocalLlmManager

/**
 * 配置中心（原主页，现在作为「设置」页使用，从 HomeActivity 的齿轮进入）。
 */
class MainActivity : BaseActivity() {

    companion object {
        /** 本地模型首次提示是否已展示 */
        private const val KEY_LOCAL_PROMPT_SHOWN = "local_model_prompt_shown"
    }

    /** 本次进入页面是否已尝试过本地模型提示（防止 onResume 重复触发） */
    private var localPromptChecked = false

    /** 通知使用权弹窗是否正在显示（防止 onCreate / onResume 重复弹出） */
    private var notificationPromptShowing = false

    private lateinit var etApiUrl: EditText
    private lateinit var etApiKey: EditText
    private lateinit var etModel: EditText
    private lateinit var tvStatus: TextView
    private lateinit var prefs: android.content.SharedPreferences

    private var isPasswordVisible = false

    private lateinit var initialApiUrl: String
    private lateinit var initialApiKey: String
    private lateinit var initialModel: String

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        etApiUrl = findViewById(R.id.etApiUrl)
        etApiKey = findViewById(R.id.etApiKey)
        etModel = findViewById(R.id.etModel)
        tvStatus = findViewById(R.id.tvStatus)

        prefs = getSharedPreferences("app_settings", Context.MODE_PRIVATE)

        etApiUrl.setText(prefs.getString("api_url", ""))
        etApiKey.setText(prefs.getString("api_key", ""))
        etModel.setText(prefs.getString("model_name", ""))

        initialApiUrl = etApiUrl.text.toString()
        initialApiKey = etApiKey.text.toString()
        initialModel = etModel.text.toString()

        findViewById<ImageButton>(R.id.btnToggleApiKey).setOnClickListener {
            isPasswordVisible = !isPasswordVisible
            if (isPasswordVisible) {
                etApiKey.inputType = InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
            } else {
                etApiKey.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            }
            etApiKey.setSelection(etApiKey.text.length)
        }

        findViewById<Button>(R.id.btnSave).setOnClickListener {
            saveConfig()
            tvStatus.text = getString(R.string.config_saved_toast)
        }

        val switchService = findViewById<Switch>(R.id.switchService)
        switchService.isChecked = prefs.getBoolean("service_enabled", false)
        switchService.setOnCheckedChangeListener { _, isChecked ->
            prefs.edit().putBoolean("service_enabled", isChecked).apply()
            tvStatus.text = getString(
                if (isChecked) R.string.config_service_on else R.string.config_service_off
            )
        }

        findViewById<Button>(R.id.btnSelectApps).setOnClickListener {
            showAppSelectionDialog()
        }

        findViewById<Button>(R.id.btnFilterRules).setOnClickListener {
            showFilterRulesDialog()
        }

        findViewById<Button>(R.id.btnMoreSettings).setOnClickListener {
            startActivity(Intent(this, SettingsActivity::class.java))
        }

        checkAndRequestPermissions()

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (hasUnsavedChanges()) {
                    showUnsavedChangesDialog()
                } else {
                    isEnabled = false
                    onBackPressedDispatcher.onBackPressed()
                }
            }
        })
    }

    private fun hasUnsavedChanges(): Boolean {
        return etApiUrl.text.toString() != initialApiUrl ||
                etApiKey.text.toString() != initialApiKey ||
                etModel.text.toString() != initialModel
    }

    private fun showUnsavedChangesDialog() {
        AlertDialog.Builder(this)
            .setTitle(R.string.unsaved_title)
            .setMessage(R.string.unsaved_msg_config)
            .setPositiveButton(R.string.unsaved_save) { _, _ ->
                saveConfig()
                finish()
            }
            .setNegativeButton(R.string.unsaved_discard) { _, _ ->
                finish()
            }
            .setNeutralButton(R.string.unsaved_cancel, null)
            .show()
    }

    private fun saveConfig() {
        prefs.edit()
            .putString("api_url", etApiUrl.text.toString().trim())
            .putString("api_key", etApiKey.text.toString().trim())
            .putString("model_name", etModel.text.toString().trim())
            .apply()
        initialApiUrl = etApiUrl.text.toString()
        initialApiKey = etApiKey.text.toString()
        initialModel = etModel.text.toString()
    }

    private fun checkAndRequestPermissions() {
        if (androidx.core.content.ContextCompat.checkSelfPermission(
                this, android.Manifest.permission.WRITE_CALENDAR
            ) != android.content.pm.PackageManager.PERMISSION_GRANTED
        ) {
            androidx.core.app.ActivityCompat.requestPermissions(
                this,
                arrayOf(
                    android.Manifest.permission.WRITE_CALENDAR,
                    android.Manifest.permission.READ_CALENDAR
                ),
                100
            )
        } else {
            checkNotificationPermission()
        }
    }

    /** 日历权限结果返回后，继续检查通知使用权 */
    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 100) {
            checkNotificationPermission()
        }
    }

    private fun checkNotificationPermission() {
        // 弹窗正在显示时不重复弹出（onCreate 与 onResume 可能连续触发）
        if (notificationPromptShowing) return

        val pkgName = packageName
        val flat = android.provider.Settings.Secure.getString(
            contentResolver, "enabled_notification_listeners"
        )
        val isEnabled = flat != null && flat.contains(pkgName)

        if (!isEnabled) {
            notificationPromptShowing = true
            val dialog = AlertDialog.Builder(this)
                .setTitle(R.string.perm_notification_title)
                .setMessage(R.string.perm_notification_msg)
                .setPositiveButton(R.string.perm_notification_goto) { _, _ ->
                    // 跳转系统设置，返回后由 onResume 继续；此处不立即弹本地模型提示
                    startActivity(
                        Intent(android.provider.Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
                    )
                }
                .setNegativeButton(R.string.dialog_later) { _, _ ->
                    // 权限弹窗（用户选择「稍后」）关闭后，再提示本地模型
                    maybeShowLocalModelPrompt()
                }
                .create()
            dialog.setOnDismissListener { notificationPromptShowing = false }
            dialog.show()
        } else {
            // 无通知权限弹窗时，直接进入本地模型提示
            maybeShowLocalModelPrompt()
        }
    }

    /**
     * 首次进入配置中心时，在所有权限弹窗处理完之后，提示用户可安装本地模型插件。
     *
     * 次序保证：
     * - 日历权限（系统弹窗）→ onRequestPermissionsResult → checkNotificationPermission()
     * - 通知使用权（AlertDialog）关闭后 → 本方法
     * - 仅在「未展示过」且「尚无任何插件」时弹出一次
     */
    private fun maybeShowLocalModelPrompt() {
        if (localPromptChecked) return
        localPromptChecked = true

        // 只提示一次
        if (prefs.getBoolean(KEY_LOCAL_PROMPT_SHOWN, false)) return
        prefs.edit().putBoolean(KEY_LOCAL_PROMPT_SHOWN, true).apply()

        // 已装过插件就不再打扰
        if (LocalLlmManager.hasAnyPlugin(this)) return

        AlertDialog.Builder(this)
            .setTitle(R.string.local_prompt_title)
            .setMessage(R.string.local_prompt_msg)
            .setPositiveButton(R.string.local_prompt_go) { _, _ ->
                startActivity(Intent(this, AiOptionsActivity::class.java))
            }
            .setNegativeButton(R.string.local_prompt_later, null)
            .show()
    }

    override fun onResume() {
        super.onResume()
        checkNotificationPermission()
    }

    private fun showAppSelectionDialog() {
        com.example.qqaihelper.ui.AppPickerDialog(
            this,
            mode = com.example.qqaihelper.ui.AppPickerDialog.Mode.MONITOR_SELECTION,
            onSaved = { count ->
                tvStatus.text = getString(R.string.dialog_select_apps_saved, count)
            }
        ).show()
    }

    private fun showFilterRulesDialog() {
        val monitoredPackages = HomeActivity.graphFor(this).captureRules.listAll()
            .filter { it.enabled }.map { it.packageName }

        if (monitoredPackages.isEmpty()) {
            tvStatus.text = getString(R.string.dialog_filter_rules_empty)
            return
        }

        val pm = packageManager
        val appList = monitoredPackages.mapNotNull { pkg ->
            try {
                val appInfo = pm.getApplicationInfo(pkg, 0)
                val appName = pm.getApplicationLabel(appInfo).toString()
                appName to pkg
            } catch (e: Exception) {
                null
            }
        }.sortedBy { it.first }

        // 用 AppPickerDialog 的 FILTER_RULE_CANDIDATES 模式展示两行（label + package）
        val dialog = com.example.qqaihelper.ui.AppPickerDialog(
            this,
            mode = com.example.qqaihelper.ui.AppPickerDialog.Mode.FILTER_RULE_CANDIDATES
        )
        dialog.show()
        // 行点击（勾选）触发规则编辑器
        val recycler = dialog.findViewById<androidx.recyclerview.widget.RecyclerView>(
            com.example.qqaihelper.R.id.rvAppList
        )
        val adapter = recycler?.adapter as? com.example.qqaihelper.ui.AppPickerAdapter
        adapter?.onCheckedChange = { pkg, _ ->
            val appName = appList.firstOrNull { it.second == pkg }?.first ?: pkg
            dialog.dismiss()
            showRuleEditorDialog(appName, pkg)
        }
    }

    private fun showRuleEditorDialog(appName: String, packageName: String) {
        val rules = HomeActivity.graphFor(this).captureRules
        val rule = rules.get(packageName) ?: return
        val currentKeywords = rule.keywords
        val isAndLogic = rule.keywordMode == KeywordMode.AND

        val scrollView = ScrollView(this)
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(40, 20, 40, 20)
        }
        scrollView.addView(container)
        val statsView = TextView(this)
        statsView.visibility = android.view.View.GONE
        container.addView(statsView)

        val keywordEditTexts = mutableListOf<EditText>()

        fun addKeywordInput(keyword: String = "") {
            val et = EditText(this).apply {
                hint = getString(R.string.dialog_filter_keyword_hint)
                setText(keyword)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { setMargins(0, 10, 0, 10) }
            }
            container.addView(et)
            keywordEditTexts.add(et)
        }

        if (currentKeywords.isEmpty()) {
            addKeywordInput()
        } else {
            currentKeywords.forEach { addKeywordInput(it) }
        }

        val btnAdd = Button(this).apply {
            text = getString(R.string.dialog_filter_add_keyword)
            setOnClickListener { addKeywordInput() }
        }
        container.addView(btnAdd)

        val switchLogic = Switch(this).apply {
            text = getString(
                if (isAndLogic) R.string.dialog_filter_logic_and else R.string.dialog_filter_logic_or
            )
            isChecked = isAndLogic
            setOnCheckedChangeListener { _, isChecked ->
                text = getString(
                    if (isChecked) R.string.dialog_filter_logic_and else R.string.dialog_filter_logic_or
                )
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { setMargins(0, 40, 0, 0) }
        }
        container.addView(switchLogic)

        val genericSwitch = Switch(this).apply {
            setText(R.string.dialog_filter_generic_enabled)
            isChecked = rule.genericRuleEnabled
        }
        val genericPrompt = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            setHint(R.string.dialog_filter_generic_hint)
            setText(rule.genericPrompt.orEmpty())
            minLines = 3
            isEnabled = genericSwitch.isChecked
        }
        genericSwitch.setOnCheckedChangeListener { _, checked -> genericPrompt.isEnabled = checked }
        container.addView(genericSwitch)
        container.addView(genericPrompt)

        val dialog = AlertDialog.Builder(this)
            .setTitle(getString(R.string.dialog_filter_editor_title, appName))
            .setView(scrollView)
            .setPositiveButton(R.string.dialog_save, null)
            .setNegativeButton(R.string.dialog_cancel, null)
            .show()
        lifecycleScope.launch {
            val stats = withContext(Dispatchers.IO) {
                try {
                    HomeActivity.graphFor(this@MainActivity).ruleStats.lastSevenDays(packageName, LocalDate.now())
                } catch (_: SQLiteException) {
                    null
                }
            }
            if (stats != null && dialog.isShowing) {
                val percent = NumberFormat.getPercentInstance()
                fun rate(count: Long, total: Long): String =
                    if (total == 0L) getString(R.string.dialog_filter_stats_no_rate)
                    else percent.format(count.toDouble() / total)
                val summary = getString(
                    R.string.dialog_filter_stats_summary, stats.captured, stats.keywordHit,
                    rate(stats.keywordHit, stats.captured), stats.genericJudged, stats.genericKept,
                    rate(stats.genericKept, stats.genericJudged)
                )
                statsView.text = if (stats.genericJudged >= 10 && stats.genericKept.toDouble() / stats.genericJudged < 0.2) {
                    "$summary\n${getString(R.string.dialog_filter_stats_low_rate)}"
                } else summary
                statsView.visibility = android.view.View.VISIBLE
            }
        }
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val keywords = keywordEditTexts.map { it.text.toString().trim() }.filter { it.isNotEmpty() }
            val prompt = genericPrompt.text.toString().trim().ifEmpty { null }
            if (genericSwitch.isChecked && prompt == null) {
                genericPrompt.error = getString(R.string.dialog_filter_generic_required)
                genericPrompt.requestFocus()
                return@setOnClickListener
            }
            val mode = if (switchLogic.isChecked) KeywordMode.AND else KeywordMode.OR
            if (rules.updateFilters(packageName, keywords, mode, genericSwitch.isChecked, prompt)) {
                tvStatus.text = getString(R.string.dialog_filter_saved, appName)
                dialog.dismiss()
            } else {
                tvStatus.text = getString(R.string.dialog_filter_save_fail)
                dialog.dismiss()
            }
        }
    }
}
