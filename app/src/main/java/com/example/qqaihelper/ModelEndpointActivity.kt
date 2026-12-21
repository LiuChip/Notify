package com.example.qqaihelper

import android.content.Context
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.lifecycle.lifecycleScope
import com.example.qqaihelper.ai.DiscoveredModel
import com.example.qqaihelper.ai.CloudModelSettings
import com.example.qqaihelper.ai.ModelEndpointException
import com.example.qqaihelper.ai.OpenAiModelCatalogClient
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar
import com.google.android.material.textfield.TextInputEditText
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** Modern endpoint configuration, model discovery, and connectivity check screen. */
class ModelEndpointActivity : BaseActivity() {
    private val preferences by lazy { getSharedPreferences(AiOptionsActivity.PREFS_NAME, Context.MODE_PRIVATE) }
    private val catalogClient by lazy { OpenAiModelCatalogClient() }
    private val cloud by lazy { CloudModelSettings(preferences) }
    private lateinit var clearKey: android.widget.CheckBox
    private lateinit var endpointInput: TextInputEditText
    private lateinit var keyInput: TextInputEditText
    private lateinit var modelInput: TextInputEditText
    private lateinit var statusText: TextView
    private lateinit var progress: ProgressBar
    private lateinit var connectionButton: View
    private lateinit var discoveryButton: View
    private var requestJob: Job? = null
    private var initialValues = EndpointValues("", "", "")
    private var busy = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_model_endpoint)
        findViewById<com.google.android.material.appbar.MaterialToolbar>(R.id.modelEndpointToolbar)
            .setNavigationOnClickListener { handleBack() }
        endpointInput = findViewById(R.id.modelEndpointUrl)
        keyInput = findViewById(R.id.modelEndpointKey)
        modelInput = findViewById(R.id.modelEndpointModel)
        statusText = findViewById(R.id.modelEndpointStatus)
        progress = findViewById(R.id.modelEndpointProgress)
        connectionButton = findViewById(R.id.modelEndpointTestConnection)
        discoveryButton = findViewById(R.id.modelEndpointDiscoverModels)

        val loaded = readValues()
        endpointInput.setText(loaded.endpoint)
        clearKey = bindModelKeyOptions(cloud, keyInput)
        modelInput.setText(loaded.model)
        initialValues = loaded

        connectionButton.setOnClickListener { runEndpointRequest(discover = false) }
        discoveryButton.setOnClickListener { runEndpointRequest(discover = true) }
        findViewById<View>(R.id.modelEndpointSave).setOnClickListener {
            if (!saveValues()) return@setOnClickListener
            Snackbar.make(findViewById(R.id.modelEndpointSave), "模型设置已保存", Snackbar.LENGTH_SHORT).show()
            finish()
        }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() = handleBack()
        })
    }

    override fun onDestroy() {
        requestJob?.cancel()
        super.onDestroy()
    }

    private fun readValues() = EndpointValues(
        preferences.getString(AiOptionsActivity.KEY_API_URL, "").orEmpty(),
        "",
        preferences.getString(AiOptionsActivity.KEY_MODEL_NAME, "").orEmpty(),
    )

    private fun currentValues() = EndpointValues(
        endpointInput.text?.toString()?.trim().orEmpty(),
        keyInput.text?.toString()?.trim().orEmpty(),
        modelInput.text?.toString()?.trim().orEmpty(),
    )

    private fun saveValues(): Boolean {
        val values = currentValues()
        if (!cloud.save(values.endpoint, values.apiKey, values.model, clearKey.isChecked)) {
            Snackbar.make(findViewById(R.id.modelEndpointSave), R.string.config_key_error, Snackbar.LENGTH_LONG).show()
            return false
        }
        return true
    }

    private fun handleBack() {
        if (currentValues() == initialValues && !clearKey.isChecked) {
            finish()
            return
        }
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.unsaved_title)
            .setMessage(R.string.unsaved_msg_config)
            .setPositiveButton(R.string.unsaved_save) { _, _ -> if (saveValues()) finish() }
            .setNegativeButton(R.string.unsaved_discard) { _, _ -> finish() }
            .setNeutralButton(R.string.unsaved_cancel, null)
            .show()
    }

    private fun runEndpointRequest(discover: Boolean) {
        if (busy) return
        val values = currentValues()
        if (values.endpoint.isBlank()) {
            statusText.text = "请填写 API 端点"
            endpointInput.requestFocus()
            return
        }
        val key = if (clearKey.isChecked) null else cloud.resolve(values.endpoint, values.apiKey)
        if (key == null) {
            statusText.text = "请检查 HTTPS 地址和 API Key，更换站点时请重新输入密钥"
            keyInput.requestFocus()
            return
        }
        requestJob?.cancel()
        busy = true
        renderBusy()
        statusText.text = if (discover) "正在读取模型列表…" else "正在测试连接…"
        requestJob = lifecycleScope.launch {
            try {
                val result = catalogClient.testConnection(values.endpoint, key)
                if (discover) {
                    if (result.models.isEmpty()) {
                        statusText.text = "连接成功，但没有发现可用模型"
                    } else {
                        statusText.text = "连接成功，发现 ${result.models.size} 个模型"
                        showModelPicker(result.models)
                    }
                } else {
                    statusText.text = "连接成功 · HTTP ${result.httpCode} · ${result.models.size} 个模型可见"
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: ModelEndpointException) {
                statusText.text = error.message ?: "连接失败"
            } catch (_: Exception) {
                statusText.text = "连接失败，请稍后重试"
            } finally {
                busy = false
                renderBusy()
            }
        }
    }

    private fun renderBusy() {
        progress.visibility = if (busy) View.VISIBLE else View.GONE
        connectionButton.isEnabled = !busy
        discoveryButton.isEnabled = !busy
    }

    private fun showModelPicker(models: List<DiscoveredModel>) {
        val context = this
        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(ModelPickerDialogLayout.TOP_PADDING_DP), dp(20), 0)
        }
        val search = EditText(context).apply {
            hint = "搜索模型或提供方 · ${models.size} 个模型"
            setSingleLine(true)
            setCompoundDrawablesWithIntrinsicBounds(R.drawable.ic_search, 0, 0, 0)
            compoundDrawablePadding = dp(10)
            setPadding(dp(12), dp(10), dp(12), dp(10))
            background = androidx.core.content.ContextCompat.getDrawable(context, R.drawable.input_bg)
        }
        val rows = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        val scroll = ScrollView(context).apply {
            isFillViewport = true
            addView(rows, LinearLayout.LayoutParams(-1, -2))
        }
        root.addView(search, LinearLayout.LayoutParams(-1, dp(ModelPickerDialogLayout.SEARCH_HEIGHT_DP)))
        root.addView(
            scroll,
            LinearLayout.LayoutParams(-1, dp(ModelPickerDialogLayout.LIST_HEIGHT_DP)).apply {
                topMargin = dp(ModelPickerDialogLayout.LIST_GAP_DP)
            },
        )

        val dialog = MaterialAlertDialogBuilder(context)
            .setTitle("选择模型")
            .setView(root)
            .setNegativeButton("取消", null)
            .create()

        fun render(query: String) {
            rows.removeAllViews()
            scroll.scrollTo(0, 0)
            val filtered = filterModelCatalog(models, query)
            if (filtered.isEmpty()) {
                rows.addView(TextView(context).apply {
                    text = "没有匹配的模型"
                    gravity = Gravity.CENTER
                    setPadding(0, dp(36), 0, dp(36))
                })
                return
            }
            filtered.groupBy(DiscoveredModel::provider).forEach { (provider, entries) ->
                rows.addView(TextView(context).apply {
                    text = provider
                    setTextColor(0xFF6B7280.toInt())
                    textSize = 12f
                    setPadding(dp(8), dp(12), dp(8), dp(6))
                })
                entries.forEach { entry ->
                    rows.addView(TextView(context).apply {
                        text = entry.id
                        textSize = 15f
                        setTextColor(0xFF202124.toInt())
                        gravity = Gravity.CENTER_VERTICAL
                        minHeight = dp(40)
                        setPadding(dp(12), dp(4), dp(12), dp(4))
                        isClickable = true
                        isFocusable = true
                        background = androidx.core.content.ContextCompat.getDrawable(context, android.R.drawable.list_selector_background)
                        setOnClickListener {
                            modelInput.setText(entry.id)
                            modelInput.setSelection(modelInput.text?.length ?: 0)
                            dialog.dismiss()
                        }
                    })
                }
            }
        }

        render("")
        search.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                render(s?.toString().orEmpty())
            }
            override fun afterTextChanged(s: Editable?) = Unit
        })
        dialog.show()
        dialog.window?.setLayout(-1, dp(560))
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private data class EndpointValues(val endpoint: String, val apiKey: String, val model: String) {
        override fun toString() = "EndpointValues([redacted])"
    }
}
