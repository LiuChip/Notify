package com.example.qqaihelper.ai

import org.json.JSONArray
import org.json.JSONObject

/** Function arguments stay opaque until the complete assistant batch reaches the dispatcher. */
data class ToolCall(val id: String, val name: String, val arguments: String)

internal fun LlmMessage.toChatJson(capabilities: ProviderCapabilities = ProviderCapabilities()): JSONObject = JSONObject().apply {
    put("role", role)
    if (attachments.isEmpty()) {
        put("content", if (toolCalls.isNotEmpty() && content.isEmpty()) JSONObject.NULL else content)
    } else {
        if (role != "user" || toolCalls.isNotEmpty()) throw LlmException("只有用户消息可以携带附件")
        val parts = JSONArray()
        if (content.isNotEmpty()) parts.put(JSONObject().put("type", "text").put("text", content))
        attachments.forEach { attachment ->
            if (!capabilities.supports(attachment.mimeType)) {
                throw LlmException("当前 Provider 没有明确声明支持此附件类型。", kind = LlmException.Kind.ATTACHMENT)
            }
            if (attachment.bytes.isEmpty() || attachment.bytes.size > 8 * 1024 * 1024) {
                throw LlmException("附件为空或超过 8 MiB", kind = LlmException.Kind.ATTACHMENT)
            }
            if ('/' in attachment.name || '\\' in attachment.name ||
                !attachment.mimeType.matches(Regex("[a-z0-9.+_-]+/[a-z0-9.+_-]+"))) {
                throw LlmException("附件名称或格式无效", kind = LlmException.Kind.ATTACHMENT)
            }
            val dataUrl = "data:${attachment.mimeType};base64,${java.util.Base64.getEncoder().encodeToString(attachment.bytes)}"
            if (attachment.mimeType.startsWith("image/")) {
                parts.put(JSONObject().put("type", "image_url")
                    .put("image_url", JSONObject().put("url", dataUrl)))
            } else {
                parts.put(JSONObject().put("type", "file")
                    .put("file", JSONObject().put("filename", attachment.name).put("file_data", dataUrl)))
            }
        }
        put("content", parts)
    }
    toolCallId?.let { put("tool_call_id", it) }
    if (toolCalls.isNotEmpty()) put("tool_calls", JSONArray().apply {
        toolCalls.forEach { call ->
            put(JSONObject().put("id", call.id).put("type", "function").put("function",
                JSONObject().put("name", call.name).put("arguments", call.arguments)))
        }
    })
}

/** Handles interleaved SSE deltas as well as a non-streaming message's full array. */
internal class ToolCallBuffer {
    private class Parts {
        val id = StringBuilder()
        val name = StringBuilder()
        val args = StringBuilder()
    }
    private val byIndex = sortedMapOf<Int, Parts>()
    private var finishReason: String? = null

    fun append(choice: JSONObject, message: JSONObject?): Boolean {
        (choice.opt("finish_reason") as? String)?.takeIf { it.isNotBlank() }?.let { finishReason = it }
        if (message == null || message.isNull("tool_calls")) return false
        val calls = message.optJSONArray("tool_calls") ?: invalid()
        var received = false
        for (i in 0 until calls.length()) {
            val call = calls.optJSONObject(i) ?: invalid()
            val index = if (call.has("index")) call.opt("index") as? Int ?: invalid() else i
            if (index !in 0 until MAX_CALLS || (!call.isNull("type") && call.opt("type") != "function")) invalid()
            val parts = byIndex.getOrPut(index) { Parts() }
            fun read(obj: JSONObject, key: String, target: StringBuilder, limit: Int) {
                if (obj.isNull(key)) return
                val fragment = obj.opt(key) as? String ?: invalid()
                if (fragment.isNotEmpty()) received = true
                if (target.length + fragment.length > limit) invalid()
                target.append(fragment)
            }
            read(call, "id", parts.id, 256)
            if (!call.isNull("function")) {
                val function = call.optJSONObject("function") ?: invalid()
                read(function, "name", parts.name, 128)
                read(function, "arguments", parts.args, 8192)
            }
        }
        return received
    }

    fun finish(content: String, completed: Boolean): LlmMessage {
        if (!completed && finishReason == null) throw LlmException("模型输出中途断开")
        if (finishReason !in setOf(null, "stop", "tool_calls")) throw LlmException("模型未完整生成响应")
        if (finishReason == "tool_calls" && byIndex.isEmpty()) invalid()
        val calls = byIndex.values.mapIndexed { i, parts ->
            if (i !in byIndex || parts.id.isBlank() || parts.name.isBlank()) invalid()
            ToolCall(parts.id.toString(), parts.name.toString(), parts.args.toString())
        }
        if (calls.distinctBy { it.id }.size != calls.size) invalid()
        if (calls.isEmpty() && content.isBlank()) throw LlmException("LLM 响应 content 为空")
        return LlmMessage("assistant", content, calls)
    }

    private fun invalid(): Nothing = throw LlmException("模型工具调用不完整或格式无效")

    companion object { const val MAX_CALLS = 8 }
}

/** Stored with its assistant row so history trimming/edit/retract cannot split a call from its result. */
internal object ToolHistory {
    /** Raw program/file inputs and outputs are needed for this round only. */
    fun receipts(batch: List<LlmMessage>): List<LlmMessage> {
        val calls = batch.first().toolCalls
        if (calls.all { it.name == "create_schedule" }) return batch
        return listOf(batch.first().copy(content = "", toolCalls = calls.map { it.copy(arguments = "{}") })) +
            batch.drop(1).map { row ->
                val result = JSONObject(row.content)
                row.copy(content = JSONObject().put("status", result.getString("status"))
                    .put("message", result.getString("message")).toString())
            }
    }

    fun encode(messages: List<LlmMessage>): String = JSONArray().apply {
        messages.forEach { put(it.toChatJson()) }
    }.toString()

    fun statuses(raw: String): Set<String> = if (raw == "[]") emptySet() else
        decode(raw).filter { it.role == "tool" }.mapNotNullTo(mutableSetOf()) {
            runCatching { JSONObject(it.content).getString("status") }.getOrNull()
        }

    fun decode(raw: String): List<LlmMessage> = try {
        val data = JSONArray(raw)
        buildList {
            var i = 0
            while (i < data.length()) {
                val assistant = data.getJSONObject(i++)
                require(assistant.getString("role") == "assistant")
                val calls = ToolCallBuffer().apply { append(JSONObject(), assistant) }
                    .finish(assistant.opt("content") as? String ?: "", completed = true)
                require(calls.toolCalls.isNotEmpty())
                add(calls)
                for (call in calls.toolCalls) {
                    val result = data.getJSONObject(i++)
                    require(result.getString("role") == "tool" && result.getString("tool_call_id") == call.id)
                    add(LlmMessage("tool", result.getString("content"), toolCallId = call.id))
                }
            }
        }
    } catch (_: Exception) { emptyList() }
}
