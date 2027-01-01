package com.example.qqaihelper

import android.content.Intent
import android.os.Bundle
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
import com.example.qqaihelper.ai.ModelServices
import com.example.qqaihelper.ai.OpenAiEndpoints
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.color.MaterialColors
import com.google.android.material.snackbar.Snackbar
import com.google.android.material.textfield.TextInputEditText
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** Edits a single service. Its name and model catalog can change independently. */
class ModelEndpointActivity : BaseActivity() {
    private val services by lazy { ModelServices(this) }
    private val serviceId by lazy { intent.getStringExtra(ModelServices.EXTRA_ID) ?: services.defaultId }
    private val preferences by lazy { services.preferences(serviceId) }
    private val bindings by lazy { ModelBindingStore(preferences) }
    private val catalogClient by lazy { OpenAiModelCatalogClient() }
    private val cloud by lazy { CloudModelSettings(preferences) }
    private lateinit var clearKey: android.widget.CheckBox
    private val keyless by lazy { findViewById<android.widget.CheckBox>(R.id.deviceModelKeyless) }
    private lateinit var nameInput: TextInputEditText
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
    private var pendingCatalog: Catalog? = null
    private lateinit var initialValues: EndpointValues
    private var busy = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_model_endpoint)
        findViewById<com.google.android.material.appbar.MaterialToolbar>(R.id.modelEndpointToolbar)
            .setNavigationOnClickListener { handleBack() }
        nameInput = findViewById(R.id.modelEndpointName)
        nameInput.setText(services.name(serviceId))
        nameInput.doAfterTextChanged { nameInput.error = null }
        endpointInput = findViewById(R.id.modelEndpointUrl)
        keyInput = findViewById(R.id.modelEndpointKey)
        modelInput = findViewById(R.id.modelEndpointModel)
        form = ModelCapabilityForm(this)
        statusText = findViewById(R.id.modelEndpointStatus)
        progress = findViewById(R.id.modelEndpointProgress)
        connectionButton = findViewById(R.id.modelEndpointTestConnection)
        discoveryButton = findViewById(R.id.modelEndpointDiscoverModels)
        val configuration = resources.configuration
        if (configuration.screenWidthDp < 350 || configuration.fontScale >= 1.2f) {
            findViewById<LinearLayout>(R.id.modelEndpointActions).orientation = LinearLayout.VERTICAL
            for (button in listOf(connectionButton, discoveryButton)) {
                button.layoutParams = LinearLayout.LayoutParams(-1, -2)
            }
        }
        taskBindingButton = findViewById(R.id.modelEndpointTaskModels)
        taskBindingButton.setOnClickListener {
            if (saveValues()) {
                startActivity(Intent(this, ModelServicesActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP)
                    .putExtra("show_tasks", true))
                finish()
            }
        }

        endpointInput.setText(preferences.getString(AiOptionsActivity.KEY_API_URL, "").orEmpty())
        clearKey = bindModelKeyOptions(cloud, keyInput)
        keyless.bindLocalService(endpointInput, keyInput, cloud.keyless, clearKey)
        modelInput.setText(preferences.getString(AiOptionsActivity.KEY_MODEL_NAME, "").orEmpty())
        form.load(capabilities.resolve(), capabilities.detected(), capabilities.overrides())
        initialValues = currentValues()

        // Even if the user changes back, do not reapply old media consent to a new identity.
        endpointInput.doAfterTextChanged {
            endpointInput.error = null
            serviceChanged()
        }
        keyInput.doAfterTextChanged { serviceChanged() }
        keyless.setOnClickListener { serviceChanged() }
        clearKey.setOnClickListener { serviceChanged() }
        modelInput.doAfterTextChanged {
            modelInput.error = null
            form.load()
        }

        connectionButton.setOnClickListener { runEndpointRequest(discover = false) }
        discoveryButton.setOnClickListener { runEndpointRequest(discover = true) }
        findViewById<View>(R.id.modelEndpointSave).setOnClickListener {
            if (!saveValues()) return@setOnClickListener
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

    private fun serviceChanged() {
        pendingCatalog = null
        keyInput.error = null
        statusText.text = ""
        form.load()
    }

    private fun currentValues() = EndpointValues(
        nameInput.text?.toString()?.trim().orEmpty(),
        endpointInput.text?.toString()?.trim().orEmpty(),
        keyInput.text?.toString()?.trim().orEmpty(),
        modelInput.text?.toString()?.trim().orEmpty(),
        form.draft(), keyless.isChecked, clearKey.isChecked,
    )

    private fun saveValues(): Boolean {
        val values = currentValues()
        if (!services.validName(serviceId, values.name)) {
            return reject(nameInput, R.string.endpoint_form_name_error)
        }
        // The legacy editor may be opened just to adjust capabilities before first setup.
        if (intent.hasExtra(ModelServices.EXTRA_ID)) {
            if (values.endpoint.isEmpty()) return reject(endpointInput, R.string.endpoint_form_url_required)
            if (OpenAiEndpoints.parse(values.endpoint) == null) return reject(endpointInput, R.string.endpoint_form_url_error)
            if (!values.clear && values.apiKey.isEmpty() && !values.keyless && !cloud.hasKey) {
                return reject(keyInput, R.string.endpoint_form_key_required)
            }
            if (values.model.isEmpty()) return reject(modelInput, R.string.endpoint_form_model_required)
        }
        if (values.model.length > 256 || values.model.any(Char::isISOControl)) {
            return reject(modelInput, R.string.endpoint_form_model_error)
        }
        val effective = form.validated() ?: return false
        val catalog = pendingCatalog
        if (catalog != null && catalog.identity != bindings.fingerprint()) {
            pendingCatalog = null
            form.load()
            Snackbar.make(nameInput, R.string.cap_try_again, Snackbar.LENGTH_LONG).show()
            return false
        }
        val saved = services.save(
            serviceId, values.name, values.endpoint, values.apiKey, values.model, values.clear, values.keyless,
            effective, values.capabilities.detected, values.capabilities.overrides(), catalog?.models,
        )
        if (!saved) Snackbar.make(nameInput, R.string.config_key_error, Snackbar.LENGTH_LONG).show()
        return saved
    }

    private fun reject(field: EditText, error: Int): Boolean {
        field.error = getString(error)
        field.requestFocus()
        return false
    }

    private fun handleBack() {
        if (currentValues() == initialValues && pendingCatalog == null) {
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
            statusText.setText(R.string.endpoint_form_url_required)
            endpointInput.requestFocus()
            return
        }
        val key = if (clearKey.isChecked) null else cloud.resolve(values.endpoint, values.apiKey, values.keyless)
        if (key == null) {
            statusText.setText(R.string.config_key_error)
            keyInput.requestFocus()
            return
        }
        requestJob?.cancel()
        val requestIdentity = bindings.fingerprint()
        busy = true
        renderBusy()
        statusText.setText(if (discover) R.string.endpoint_form_loading else R.string.endpoint_form_testing)
        requestJob = lifecycleScope.launch {
            try {
                val result = catalogClient.testConnection(values.endpoint, key)
                if (values != currentValues() || requestIdentity != bindings.fingerprint()) {
                    statusText.setText(R.string.cap_try_again)
                    return@launch
                }
                if (discover) {
                    pendingCatalog = Catalog(requestIdentity, result.models)
                    if (result.models.isEmpty()) {
                        statusText.setText(R.string.endpoint_form_empty)
                    } else {
                        statusText.text = getString(R.string.endpoint_form_found, result.models.size)
                        showModelPicker(result.models)
                    }
                } else {
                    result.models.firstOrNull { it.id == values.model }?.let { form.showSource(it.capabilities) }
                    statusText.text = getString(R.string.endpoint_form_connected, result.httpCode, result.models.size)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: ModelEndpointException) {
                statusText.text = error.message ?: getString(R.string.endpoint_form_connection_failed)
            } catch (_: Exception) {
                statusText.setText(R.string.endpoint_form_connection_failed)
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
        taskBindingButton.isEnabled = !busy
        nameInput.isEnabled = !busy
        endpointInput.isEnabled = !busy
        keyless.isEnabled = !busy
        keyInput.isEnabled = !busy && !clearKey.isChecked && !keyless.isChecked
        clearKey.isEnabled = !busy && !keyless.isChecked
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
            hint = getString(R.string.endpoint_form_search, models.size)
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
            .setTitle(R.string.endpoint_form_picker)
            .setView(root)
            .setNegativeButton(android.R.string.cancel, null)
            .create()

        fun render(query: String) {
            rows.removeAllViews()
            scroll.scrollTo(0, 0)
            val filtered = filterModelCatalog(models, query)
            if (filtered.isEmpty()) {
                rows.addView(TextView(context).apply {
                    setText(R.string.endpoint_form_no_match)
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
                        minHeight = resources.getDimensionPixelSize(R.dimen.notify_touch_target_min)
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
        search.doAfterTextChanged { render(it?.toString().orEmpty()) }
        dialog.show()
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private class Catalog(val identity: String, val models: List<DiscoveredModel>)

    private data class EndpointValues(
        val name: String, val endpoint: String, val apiKey: String, val model: String,
        val capabilities: ModelCapabilityForm.Draft, val keyless: Boolean, val clear: Boolean,
    ) {
        override fun toString() = "EndpointValues([redacted])"
    }
}
