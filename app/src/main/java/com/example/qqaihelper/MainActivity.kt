package com.example.qqaihelper

import android.content.Context
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.os.Bundle
import android.text.InputType
import android.widget.*
import androidx.activity.OnBackPressedCallback
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.example.qqaihelper.ui.RuleEditorDialog
import com.example.qqaihelper.ai.CloudModelSettings
import com.example.qqaihelper.security.CapabilityPolicy
import com.example.qqaihelper.security.SystemAccess
import com.example.qqaihelper.localllm.LocalLlmManager

/**
 * 配置中心（原主页，现在作为「设置」页使用，从 HomeActivity 的齿轮进入）。
 */
class MainActivity : BaseActivity() {

    companion object {
        /** 本地模型首次提示是否已展示 */
        private const val KEY_LOCAL_PROMPT_SHOWN = "local_model_prompt_shown"
        const val EXTRA_EDIT_CAPTURE_RULE = "edit_capture_rule_package"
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
    private val cloud by lazy { CloudModelSettings(prefs) }
    private lateinit var clearKey: CheckBox
    private val keyless by lazy { findViewById<CheckBox>(R.id.deviceModelKeyless) }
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
        clearKey = bindModelKeyOptions(cloud, etApiKey)
        keyless.bindLocalService(etApiUrl, etApiKey, cloud.keyless, clearKey)
        etModel.setText(prefs.getString("model_name", ""))

        initialApiUrl = etApiUrl.text.toString()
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
            if (saveConfig()) tvStatus.text = getString(R.string.config_saved_toast)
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
        intent.getStringExtra(EXTRA_EDIT_CAPTURE_RULE)?.let { packageName ->
            val label = try {
                packageManager.getApplicationLabel(packageManager.getApplicationInfo(packageName, 0)).toString()
            } catch (_: Exception) { packageName }
            showRuleEditorDialog(label, packageName)
        }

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
                etApiKey.text.isNotEmpty() || clearKey.isChecked || keyless.isChecked != cloud.keyless ||
                etModel.text.toString() != initialModel
    }

    private fun showUnsavedChangesDialog() {
        AlertDialog.Builder(this)
            .setTitle(R.string.unsaved_title)
            .setMessage(R.string.unsaved_msg_config)
            .setPositiveButton(R.string.unsaved_save) { _, _ ->
                if (saveConfig()) finish()
            }
            .setNegativeButton(R.string.unsaved_discard) { _, _ ->
                finish()
            }
            .setNeutralButton(R.string.unsaved_cancel, null)
            .show()
    }

    private fun saveConfig(): Boolean {
        if (!cloud.save(etApiUrl.text.toString().trim(), etApiKey.text.toString().trim(),
                etModel.text.toString().trim(), clearKey.isChecked, keyless.isChecked)) {
            tvStatus.setText(R.string.config_key_error)
            Toast.makeText(this, R.string.config_key_error, Toast.LENGTH_LONG).show()
            return false
        }
        etApiKey.text.clear()
        clearKey = bindModelKeyOptions(cloud, etApiKey)
        initialApiUrl = etApiUrl.text.toString()
        initialModel = etModel.text.toString()
        return true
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

        val isEnabled = CapabilityPolicy.android(this).system(SystemAccess.LISTENER)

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

    fun showRuleEditorDialog(appName: String, packageName: String) {
        RuleEditorDialog.show(this, lifecycleScope, appName, packageName, tvStatus)
    }

}
