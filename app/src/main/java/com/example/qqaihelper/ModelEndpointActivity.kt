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
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.lifecycleScope
import com.example.qqaihelper.ai.DiscoveredModel
import com.example.qqaihelper.ai.CloudModelSettings
import com.example.qqaihelper.ai.ModelEndpointException
import com.example.qqaihelper.ai.OpenAiModelCatalogClient
import com.example.qqaihelper.ai.ModelCapabilitiesStore
import com.example.qqaihelper.ai.ModelBindingStore
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.color.MaterialColors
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
    private val capabilities by lazy { ModelCapabilitiesStore(preferences) }
    private lateinit var form: ModelCapabilityForm
    private lateinit var statusText: TextView
    private lateinit var progress: ProgressBar
    private lateinit var connectionButton: View
    private lateinit var discoveryButton: View
    private lateinit var taskBindingButton: View
    private var requestJob: Job? = null
    private var selectingTaskBinding = false
    private var taskCatalogIdentity: String? = null
    private lateinit var initialValues: EndpointValues
    private var busy = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_model_endpoint)
        findViewById<com.google.android.material.appbar.MaterialToolbar>(R.id.modelEndpointToolbar)
            .setNavigationOnClickListener { handleBack() }
        endpointInput = findViewById(R.id.modelEndpointUrl)
        keyInput = findViewById(R.id.modelEndpointKey)
        modelInput = findViewById(R.id.modelEndpointModel)
        form = ModelCapabilityForm(this)
        statusText = findViewById(R.id.modelEndpointStatus)
        progress = findViewById(R.id.modelEndpointProgress)
        connectionButton = findViewById(R.id.modelEndpointTestConnection)
        discoveryButton = findViewById(R.id.modelEndpointDiscoverModels)
        taskBindingButton = findViewById(R.id.modelEndpointTaskModels)
        taskBindingButton.setOnClickListener {
            if (saveValues()) {
                selectingTaskBinding = true
                runEndpointRequest(discover = true)
            }
        }

        endpointInput.setText(preferences.getString(AiOptionsActivity.KEY_API_URL, "").orEmpty())
        clearKey = bindModelKeyOptions(cloud, keyInput)
        modelInput.setText(preferences.getString(AiOptionsActivity.KEY_MODEL_NAME, "").orEmpty())
        form.load(capabilities.resolve(), capabilities.detected(), capabilities.overrides())
        initialValues = currentValues()

        // Even if the user changes back, do not reapply old media consent to a new identity.
        listOf(endpointInput, keyInput, modelInput).forEach { field ->
            field.doAfterTextChanged { form.load() }
        }
        clearKey.setOnClickListener { form.load() }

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

    private fun currentValues() = EndpointValues(
        endpointInput.text?.toString()?.trim().orEmpty(),
        keyInput.text?.toString()?.trim().orEmpty(),
        modelInput.text?.toString()?.trim().orEmpty(),
        form.draft(),
    )

    private fun saveValues(): Boolean {
        val values = currentValues()
        val effective = form.validated() ?: return false
        if (!cloud.save(values.endpoint, values.apiKey, values.model, clearKey.isChecked)) {
            Snackbar.make(findViewById(R.id.modelEndpointSave), R.string.config_key_error, Snackbar.LENGTH_LONG).show()
            return false
        }
        try {
            capabilities.save(effective, values.capabilities.detected, values.capabilities.overrides())
        } catch (_: IllegalStateException) {
            Snackbar.make(findViewById(R.id.modelEndpointSave), R.string.cap_save_error, Snackbar.LENGTH_LONG).show()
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
        val requestValues = values
        val requestIdentity = if (selectingTaskBinding) ModelBindingStore(preferences).fingerprint() else null
        busy = true
        renderBusy()
        statusText.text = if (discover) "正在读取模型列表…" else "正在测试连接…"
        requestJob = lifecycleScope.launch {
            try {
                val result = catalogClient.testConnection(values.endpoint, key)
                if (requestValues != currentValues() ||
                    (requestIdentity != null && requestIdentity != ModelBindingStore(preferences).fingerprint())
                ) {
                    statusText.setText(R.string.cap_try_again)
                    return@launch
                }
                if (discover) {
                    if (result.models.isEmpty()) {
                        statusText.text = "连接成功，但没有发现可用模型"
                    } else {
                        statusText.text = "连接成功，发现 ${result.models.size} 个模型"
                        if (selectingTaskBinding) {
                            selectingTaskBinding = false
                            taskCatalogIdentity = requestIdentity
                            showTaskPurposePicker(result.models)
                        } else showModelPicker(result.models)
                    }
                } else {
                    result.models.firstOrNull { it.id == values.model }?.let { form.showSource(it.capabilities) }
                    statusText.text = "连接成功 · HTTP ${result.httpCode} · ${result.models.size} 个模型可见"
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: ModelEndpointException) {
                statusText.text = error.message ?: "连接失败"
            } catch (_: Exception) {
                statusText.text = "连接失败，请稍后重试"
            } finally {
                if (requestIdentity != null) selectingTaskBinding = false
                busy = false
                renderBusy()
            }
        }
    }

    private fun renderBusy() {
        progress.visibility = if (busy) View.VISIBLE else View.GONE
        connectionButton.isEnabled = !busy
        discoveryButton.isEnabled = !busy
        taskBindingButton.isEnabled = !busy
        endpointInput.isEnabled = !busy
        keyInput.isEnabled = !busy && !clearKey.isChecked
        clearKey.isEnabled = !busy
        modelInput.isEnabled = !busy
        form.setEnabled(!busy)
        findViewById<View>(R.id.modelEndpointSave).isEnabled = !busy
    }

    internal fun selectModel(entry: DiscoveredModel) {
        if (modelInput.text?.toString() != entry.id) modelInput.setText(entry.id)
        modelInput.setSelection(modelInput.text?.length ?: 0)
        form.showSource(entry.capabilities)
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
                    setTextColor(MaterialColors.getColor(
                        context,
                        com.google.android.material.R.attr.colorOnSurfaceVariant,
                        0xFF6B7280.toInt(),
                    ))
                    textSize = 12f
                    setPadding(dp(8), dp(12), dp(8), dp(6))
                })
                entries.forEach { entry ->
                    rows.addView(TextView(context).apply {
                        text = entry.id
                        textSize = 15f
                        setTextColor(MaterialColors.getColor(
                            context,
                            com.google.android.material.R.attr.colorOnSurface,
                            0xFF202124.toInt(),
                        ))
                        gravity = Gravity.CENTER_VERTICAL
                        minHeight = dp(40)
                        setPadding(dp(12), dp(4), dp(12), dp(4))
                        isClickable = true
                        isFocusable = true
                        background = androidx.core.content.ContextCompat.getDrawable(context, android.R.drawable.list_selector_background)
                        setOnClickListener {
                            selectModel(entry)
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

    private fun showTaskPurposePicker(models: List<DiscoveredModel>) {
        val bindings = ModelBindingStore(preferences)
        val identity = taskCatalogIdentity ?: return
        val declarations = models.associate { it.id to it.capabilities }
        bindings.refresh(identity, declarations.keys, declarations)
        val labels = ModelBindingStore.purposes.map { purpose ->
            val name = when (purpose) {
                "notification_filter" -> "通知过滤"
                "notification" -> "通知整理"
                "analysis" -> "事项分析"
                "document" -> "文档处理"
                "organizer" -> "工作区整理"
                "subtask_decomposition" -> "子任务拆解"
                "tool_learning" -> "工具学习"
                "tool_relearn" -> "工具重新学习"
                else -> purpose
            }
            val selection = bindings.selection(purpose)
            val state = when (selection.source) {
                ModelBindingStore.Source.PRIMARY -> "跟随主模型：${selection.model}"
                ModelBindingStore.Source.EXPLICIT -> "专用：${selection.model}"
                ModelBindingStore.Source.INVALID -> "失效，待重新选择"
            }
            "$name · $state"
        }.toTypedArray()
        MaterialAlertDialogBuilder(this).setTitle("选择 AI 任务")
            .setItems(labels) { _, index ->
                showTaskModelPicker(ModelBindingStore.purposes[index], models, bindings)
            }.setNegativeButton(android.R.string.cancel, null).show()
    }

    private fun showTaskModelPicker(
        purpose: String,
        models: List<DiscoveredModel>,
        bindings: ModelBindingStore,
    ) {
        val options = listOf("跟随主模型（当前 ${preferences.getString(AiOptionsActivity.KEY_MODEL_NAME, "").orEmpty()}）") +
            models.map { "${it.id} · ${it.provider}" }
        MaterialAlertDialogBuilder(this).setTitle("专用任务模型")
            .setItems(options.toTypedArray()) { _, index ->
                if (index == 0) bindings.clear(purpose)
                else {
                    val selected = models[index - 1]
                    val identity = taskCatalogIdentity ?: return@setItems
                    if (!bindings.bind(purpose, selected.id, identity, selected.capabilities)) {
                        statusText.setText(R.string.cap_try_again)
                        return@setItems
                    }
                }
                statusText.text = if (index == 0) "此任务将跟随主模型" else "已设置专用任务模型"
                showTaskPurposePicker(models)
            }.setNegativeButton(android.R.string.cancel, null).show()
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private data class EndpointValues(
        val endpoint: String, val apiKey: String, val model: String,
        val capabilities: ModelCapabilityForm.Draft,
    ) {
        override fun toString() = "EndpointValues([redacted])"
    }
}
