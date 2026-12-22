package com.example.qqaihelper.ai

import org.json.JSONArray
import org.json.JSONObject

/** Only persist known typed fields. The model directory is untrusted and may have no metadata. */
internal object ModelMetadata {
    fun read(row: JSONObject): ProviderCapabilities? {
        val flags = row.optJSONObject("capabilities") ?: row
        val modalities = (row.optJSONArray("input_modalities")
            ?: row.optJSONObject("architecture")?.optJSONArray("input_modalities")
            ?: flags.optJSONArray("input_modalities")).names()
        val parameters = row.optJSONArray("supported_parameters").names()
        fun flag(key: String) = flags.opt(key) as? Boolean
        fun positive(key: String): Int? {
            val value = row.opt(key) ?: flags.opt(key) ?: return null
            return when (value) {
                is Int -> value.takeIf { it > 0 }
                is Long -> value.takeIf { it in 1..Int.MAX_VALUE.toLong() }?.toInt()
                else -> null
            }
        }
        val context = positive("context_length") ?: positive("context_window")
        val output = positive("max_output_tokens") ?: positive("max_completion_tokens")
        val wire = (flags.opt("dialect") ?: row.opt("dialect")) as? String
        val dialect = when (wire?.trim()?.lowercase()) {
            null, "", "standard", "openai", "chat_completions", "openai-chat-completions" -> ChatDialect.STANDARD
            "legacy" -> ChatDialect.LEGACY
            "reasoning" -> ChatDialect.REASONING
            else -> ChatDialect.UNSUPPORTED
        }
        val tools = flag("tool_calling") ?: flag("tools") ?: parameters?.contains("tools")
        val streaming = flag("streaming")
        val reasoning = flag("reasoning") ?: parameters?.contains("reasoning")
        val image = flag("image_input") ?: flag("image") ?: modalities?.contains("image")
        val file = flag("file_input") ?: flag("file") ?: modalities?.contains("file")
        val text = flag("text_input") ?: flag("text") ?: modalities?.contains("text")
        if (listOf(context, output, wire, tools, streaming, reasoning, image, file, text).all { it == null }) {
            return null
        }
        return ProviderCapabilities(
            imageInput = image == true, fileInput = file == true, textInput = text != false,
            toolCalling = tools, streaming = streaming, reasoning = reasoning, dialect = dialect,
            contextTokens = context, outputTokens = output?.takeIf { context == null || it < context },
        )
    }

    private fun JSONArray?.names(): Set<String>? {
        if (this == null || length() !in 1..128) return null
        return (0 until length()).mapNotNull { (opt(it) as? String)?.trim()?.lowercase() }
            .filter(String::isNotBlank).toSet().takeIf { it.isNotEmpty() }
    }

    fun encode(value: ProviderCapabilities): String = JSONObject()
        .put("text_input", value.textInput)
        .put("image_input", value.imageInput)
        .put("file_input", value.fileInput)
        .put("tool_calling", value.toolCalling)
        .put("streaming", value.streaming)
        .put("reasoning", value.reasoning)
        .put("dialect", value.dialect.name)
        .put("context_length", value.contextTokens)
        .put("max_output_tokens", value.outputTokens)
        .toString()

    fun decode(raw: Any?): ProviderCapabilities? {
        if (raw !is String || raw.length > 1024) return null
        return try {
            read(JSONObject(raw))
        } catch (_: org.json.JSONException) {
            null
        }
    }
}
