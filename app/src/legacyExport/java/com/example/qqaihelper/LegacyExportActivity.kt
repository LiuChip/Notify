package com.example.qqaihelper

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.text.InputFilter
import android.text.InputType
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Separate launcher for the original application ID. Never start the normal app graph. */
class LegacyExportActivity : Activity() {
    private lateinit var state: ExportState
    private lateinit var password: EditText
    private lateinit var confirmation: EditText
    private lateinit var chats: CheckBox
    private lateinit var export: Button
    private lateinit var status: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (packageName != LegacyExport.LEGACY_PACKAGE) {
            finish()
            return
        }
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        state = lastNonConfigurationInstance as? ExportState ?: ExportState()
        val padding = (20 * resources.displayMetrics.density).toInt()
        val fields = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(padding, padding, padding, padding)
            importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        }
        val scroll = ScrollView(this).apply { addView(fields) }
        ViewCompat.setOnApplyWindowInsetsListener(scroll) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or
                WindowInsetsCompat.Type.displayCutout() or WindowInsetsCompat.Type.ime())
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
        fields.addView(TextView(this).apply {
            text = "迁移到 Notify"
            textSize = 26f
            ViewCompat.setAccessibilityHeading(this, true)
        })
        fields.addView(TextView(this).apply {
            text = "此过渡版本只用于导出。将从旧数据库副本导出日程、草稿、画像、通知规则和定时设置。没有日程库时会读取应用私有目录中的旧备忘。\n\n" +
                "不会导出 API 密钥、工具、授权或工作区。备份包含私人信息，请妥善保管文件和密码。忘记密码将无法恢复备份。"
            setPadding(0, padding, 0, padding)
        })
        chats = CheckBox(this).apply {
            text = "同时导出 AI 对话和附件"
            isChecked = state.includeChats
            setOnCheckedChangeListener { _, checked -> state.includeChats = checked }
        }
        fields.addView(chats)
        password = passwordField("备份密码（至少 8 个字符）")
        confirmation = passwordField("再次输入备份密码")
        fields.addView(password)
        fields.addView(confirmation)
        export = Button(this).apply {
            text = "选择位置并加密导出"
            setOnClickListener { chooseDestination() }
        }
        fields.addView(export)
        status = TextView(this).apply { accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE }
        fields.addView(status)
        setContentView(scroll)
        state.update = ::render
        render()
    }

    private fun passwordField(label: String) = EditText(this).apply {
        hint = label
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD or
            InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        filters = arrayOf(InputFilter.LengthFilter(1024))
        isSaveEnabled = false
    }

    private fun render() {
        val ready = !state.running && state.pending == null
        listOf(password, confirmation, chats, export).forEach { it.isEnabled = ready }
        status.text = state.message
    }

    private fun chooseDestination() {
        if (state.pending != null || state.running) return
        if (password.length() < 8 || password.length() != confirmation.length() ||
            password.text.indices.any { password.text[it] != confirmation.text[it] }) {
            state.message = "请确认两次密码一致，并且至少有 8 个字符。"
            render()
            return
        }
        state.pending = CharArray(password.length()) { password.text[it] }
        password.text.clear()
        confirmation.text.clear()
        state.message = ""
        render()
        try {
            startActivityForResult(Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                type = "application/octet-stream"
                addCategory(Intent.CATEGORY_OPENABLE)
                putExtra(Intent.EXTRA_LOCAL_ONLY, true)
                putExtra(Intent.EXTRA_TITLE, "Notify_migration_" + System.currentTimeMillis() + ".zip")
            }, CREATE_ARCHIVE)
        } catch (_: Exception) {
            state.cancel()
            state.message = "无法打开系统文件选择器，请检查设备设置。"
            render()
        }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != CREATE_ARCHIVE || !::state.isInitialized) return
        val uri = data?.data
        if (resultCode != RESULT_OK || uri == null || uri.scheme != "content" || state.pending == null) {
            state.cancel()
            state.message = "未导出。需要重试时请重新输入密码。"
            render()
            return
        }
        state.write(applicationContext, uri)
    }

    override fun onRetainNonConfigurationInstance(): Any? = if (::state.isInitialized) state else null

    override fun onDestroy() {
        if (::state.isInitialized) {
            state.update = null
            if (!isChangingConfigurations) state.cancel()
        }
        super.onDestroy()
    }

    /** Retained across rotation only. No password, URI or user data is written to saved state. */
    private class ExportState {
        var includeChats = false
        var pending: CharArray? = null
        var running = false
        var message = ""
        var update: (() -> Unit)? = null

        fun cancel() {
            pending?.fill('\u0000')
            pending = null
        }

        fun write(context: Context, uri: Uri) {
            val secret = requireNotNull(pending)
            pending = null
            running = true
            message = "正在加密导出，请保持应用打开。"
            update?.invoke()
            CoroutineScope(Dispatchers.Main).launch {
                try {
                    withContext(Dispatchers.IO) {
                        requireNotNull(context.contentResolver.openOutputStream(uri, "wt")).use { stream ->
                            LegacyExport.write(context, stream, secret, includeChats)
                        }
                    }
                    message = "已导出。请在新版 Notify 的设置中选择“应用备份与迁移”，点按“预览并恢复”，选择合并并输入密码。核对数据前保留旧应用和备份。"
                } catch (_: LegacyExport.NoSource) {
                    message = "没有找到所选数据。公共目录中的 memo_list.txt 可以在新版 Notify 中单独导入。"
                } catch (_: Exception) {
                    message = "导出失败，目标文件可能不完整。请检查可用空间和保存位置，保留旧应用后重试。"
                } finally {
                    secret.fill('\u0000')
                    running = false
                    update?.invoke()
                }
            }
        }
    }

    private companion object {
        const val CREATE_ARCHIVE = 35
    }
}
