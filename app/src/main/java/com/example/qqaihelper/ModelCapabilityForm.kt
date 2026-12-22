package com.example.qqaihelper

import android.app.Activity
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.TextView
import androidx.core.widget.doAfterTextChanged
import com.example.qqaihelper.ai.ChatDialect
import com.example.qqaihelper.ai.ProviderCapabilities
import com.google.android.material.dialog.MaterialAlertDialogBuilder

/** Keep provider declarations separate from the user's choices for this endpoint and model. */
internal class ModelCapabilityForm(private val host: Activity) {
    private val summary = host.findViewById<TextView>(R.id.modelEndpointDetected)
    private val images = host.findViewById<CheckBox>(R.id.modelEndpointImageInput)
    private val files = host.findViewById<CheckBox>(R.id.modelEndpointFileInput)
    private val toolsButton = host.findViewById<Button>(R.id.modelEndpointTools)
    private val streamingButton = host.findViewById<Button>(R.id.modelEndpointStreaming)
    private val dialectButton = host.findViewById<Button>(R.id.modelEndpointDialect)
    private val context = host.findViewById<EditText>(R.id.modelEndpointContextTokens)
    private val output = host.findViewById<EditText>(R.id.modelEndpointOutputTokens)
    private val dialects = listOf(null, ChatDialect.STANDARD, ChatDialect.REASONING, ChatDialect.LEGACY)
    private var tools: Boolean? = null
    private var streaming: Boolean? = null
    private var dialect: ChatDialect? = null
    var detected: ProviderCapabilities? = null
        private set

    data class Draft(
        val detected: ProviderCapabilities?,
        val images: Boolean, val files: Boolean,
        val tools: Boolean?, val streaming: Boolean?, val dialect: ChatDialect?,
        val context: String, val output: String,
    ) {
        // A deliberate override can match the current catalog and must survive future refreshes.
        fun overrides() = buildSet {
            if (tools != null) add("toolCalling")
            if (streaming != null) add("streaming")
            if (dialect != null) add("dialect")
            if (context.isNotBlank()) add("contextTokens")
            if (output.isNotBlank()) add("outputTokens")
        }
    }

    init {
        bindChoice(toolsButton, R.string.cap_tools, listOf(null, true, false), ::choice) { tools = it }
        bindChoice(streamingButton, R.string.cap_streaming, listOf(null, true, false), ::choice) { streaming = it }
        bindChoice(dialectButton, R.string.cap_protocol, dialects, ::protocol) { dialect = it }
        listOf(context, output).forEach { field ->
            field.doAfterTextChanged {
                context.error = null
                output.error = null
            }
        }
    }

    private fun <T> bindChoice(button: Button, label: Int, values: List<T>, title: (T) -> String, select: (T) -> Unit) {
        button.setOnClickListener {
            MaterialAlertDialogBuilder(host).setTitle(label)
                .setItems(values.map(title).toTypedArray()) { _, index ->
                    select(values[index])
                    renderChoices()
                }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
        }
    }

    fun load(
        saved: ProviderCapabilities = ProviderCapabilities(),
        source: ProviderCapabilities? = null,
        overrides: Set<String>? = null,
    ) {
        images.isChecked = saved.imageInput
        files.isChecked = saved.fileInput
        val defaults = source ?: ProviderCapabilities()
        fun <T> manual(name: String, value: T, default: T): T? =
            value.takeIf { overrides?.contains(name) ?: (value != default) }
        tools = manual("toolCalling", saved.toolCalling, defaults.toolCalling)
        streaming = manual("streaming", saved.streaming, defaults.streaming)
        dialect = manual("dialect", saved.dialect, defaults.dialect)
        context.setText(manual("contextTokens", saved.contextTokens, defaults.contextTokens)?.toString().orEmpty())
        output.setText(manual("outputTokens", saved.outputTokens, defaults.outputTokens)?.toString().orEmpty())
        renderChoices()
        showSource(source)
    }

    /** A catalog declaration never grants consent to send files or images. */
    fun showSource(source: ProviderCapabilities?) {
        detected = source
        summary.text = if (source == null) host.getString(R.string.cap_no_metadata) else host.getString(
            R.string.cap_detected,
            supported(source.textInput), supported(source.toolCalling), supported(source.streaming),
            supported(source.reasoning), protocol(source.dialect),
            source.contextTokens?.toString() ?: "—", source.outputTokens?.toString() ?: "—",
            supported(source.imageInput.takeIf { it }), supported(source.fileInput.takeIf { it }),
        )
    }

    fun draft() = Draft(
        detected, images.isChecked, files.isChecked, tools, streaming, dialect,
        context.text.toString().trim(), output.text.toString().trim(),
    )

    fun validated(): ProviderCapabilities? {
        val values = draft()
        val base = detected ?: ProviderCapabilities()
        val window = if (values.context.isEmpty()) base.contextTokens else
            values.context.toIntOrNull()?.takeIf { it > 0 } ?: return reject(context, R.string.cap_positive)
        val limit = if (values.output.isEmpty()) base.outputTokens else
            values.output.toIntOrNull()?.takeIf { it > 0 } ?: return reject(output, R.string.cap_positive)
        if (limit != null && window != null && limit >= window) return reject(output, R.string.cap_output_too_large)
        return base.copy(
            imageInput = values.images, fileInput = values.files,
            toolCalling = values.tools ?: base.toolCalling, streaming = values.streaming ?: base.streaming,
            dialect = values.dialect ?: base.dialect, contextTokens = window, outputTokens = limit,
        )
    }

    private fun reject(field: EditText, message: Int): Nothing? {
        field.requestFocus()
        field.error = host.getString(message)
        return null
    }

    fun setEnabled(enabled: Boolean) {
        listOf(images, files, toolsButton, streamingButton, dialectButton, context, output).forEach {
            it.isEnabled = enabled
        }
    }

    private fun supported(value: Boolean?) = host.getString(when (value) {
        true -> R.string.cap_yes
        false -> R.string.cap_no
        null -> R.string.cap_unknown
    })

    private fun choice(value: Boolean?) = if (value == null) host.getString(R.string.cap_default) else supported(value)

    private fun protocol(value: ChatDialect?) = host.getString(when (value) {
        ChatDialect.STANDARD -> R.string.cap_standard
        ChatDialect.REASONING -> R.string.cap_reasoning
        ChatDialect.LEGACY -> R.string.cap_legacy
        ChatDialect.UNSUPPORTED -> R.string.cap_unsupported
        null -> R.string.cap_default
    })

    private fun renderChoices() {
        fun label(id: Int, value: String) = host.getString(R.string.cap_choice, host.getString(id), value)
        toolsButton.text = label(R.string.cap_tools, choice(tools))
        streamingButton.text = label(R.string.cap_streaming, choice(streaming))
        dialectButton.text = label(R.string.cap_protocol, protocol(dialect))
    }
}
