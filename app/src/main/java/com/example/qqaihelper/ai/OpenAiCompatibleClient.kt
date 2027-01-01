package com.example.qqaihelper.ai

import android.content.Context
import java.io.IOException
import java.io.InterruptedIOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okio.Buffer
import okio.utf8Size
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/**
 * OpenAI-compatible chat-completions transport for cloud providers and the local model server.
 *
 * The first model delta or first non-streaming body byte switches the first-output
 * deadline to an idle timeout. An independent total deadline bounds the entire call.
 * Failures are sanitized: HTTP response bodies, endpoint URLs, prompts, and API keys are never
 * copied into exception messages or logs.
 */
class OpenAiCompatibleClient(
    private val endpoint: String,
    private val apiKey: String,
    private val model: String,
    private val baseClient: OkHttpClient = DEFAULT_CLIENT,
    private val localModel: Boolean = false,
    private val limits: ChatTransportLimits = ChatTransportLimits(),
    private val capabilities: ProviderCapabilities = ProviderCapabilities(),
    private val callPurpose: String = "general",
    private val onUsage: ((ModelUsageReport) -> Unit)? = null,
    private val onModelUnavailable: (() -> Unit)? = null,
) : LlmClient {

    override suspend fun complete(system: String, user: String, timeoutMs: Long): String =
        completeConversation(system, listOf(LlmMessage(ROLE_USER, user)), timeoutMs)

    override suspend fun completeConversation(
        system: String,
        messages: List<LlmMessage>,
        timeoutMs: Long,
        onContent: (String) -> Unit,
        onThinking: () -> Unit,
    ): String = completeAgent(system, messages, emptyList(), timeoutMs, onContent, onThinking).content

    override suspend fun completeAgent(
        system: String,
        messages: List<LlmMessage>,
        tools: List<com.example.qqaihelper.agent.ToolDescription>,
        timeoutMs: Long,
        onContent: (String) -> Unit,
        onThinking: () -> Unit,
    ): LlmMessage {
        val target = OpenAiEndpoints.chat(endpoint, localModel)
        if (target == null && endpoint.isNotBlank()) {
            throw LlmException("LLM 端点 URL 无效", kind = LlmException.Kind.CONFIGURATION)
        }
        if (target == null || model.isBlank() ||
            (apiKey.isBlank() && !(apiKey.isEmpty() && target.isLocalHttp))) {
            throw LlmException("LLM 配置不完整：端点/密钥/模型名任一为空", kind = LlmException.Kind.CONFIGURATION)
        }
        if (timeoutMs <= 0) throw LlmException("首个模型输出等待时间必须为正数毫秒")
        if (messages.isEmpty() || messages.any {
                it.role !in ALLOWED_ROLES || (it.role == "tool") != !it.toolCallId.isNullOrBlank() ||
                    (it.toolCalls.isNotEmpty() && it.role != "assistant")
            }) {
            throw LlmException("LLM 对话消息无效")
        }
        if (capabilities.dialect == ChatDialect.UNSUPPORTED) {
            throw LlmException("当前模型的协议不兼容，请选择支持聊天补全的模型。", kind = LlmException.Kind.CAPABILITY,
                unsupported = LlmException.Unsupported.DIALECT)
        }
        if (!capabilities.textInput) {
            throw LlmException("当前模型不支持文本输入，请更换模型。", kind = LlmException.Kind.CAPABILITY,
                unsupported = LlmException.Unsupported.TEXT)
        }
        if (capabilities.toolCalling == false &&
            (tools.isNotEmpty() || messages.any { it.role == "tool" || it.toolCalls.isNotEmpty() })
        ) {
            throw LlmException("当前模型不支持工具调用或工具记录，请更换模型。", kind = LlmException.Kind.CAPABILITY,
                unsupported = LlmException.Unsupported.TOOLS)
        }
        messages.flatMap { it.attachments }.firstOrNull { !capabilities.supports(it.mimeType) }?.let { file ->
            val kind = if (file.mimeType.startsWith("image/")) "图片" else "文件"
            throw LlmException(
                if (localModel) "当前本地模型没有声明${kind}输入能力。请移除附件，或选择已明确配置该能力的云端主模型。"
                else "当前主模型尚未明确配置 $kind 输入能力。请在模型端点中核对服务商协议并显式启用后重试。",
                kind = LlmException.Kind.ATTACHMENT,
            )
        }
        if (localModel && messages.any { it.attachments.isNotEmpty() }) {
            throw LlmException("本地模型暂不支持附件。", kind = LlmException.Kind.ATTACHMENT)
        }
        val payloadMessages = JSONArray().put(JSONObject().put("role", ROLE_SYSTEM).put("content", system))
        val streaming = capabilities.streaming != false
        val payload = JSONObject()
            .put("model", model)
            .put("stream", streaming)
            .put("messages", payloadMessages)
        if (capabilities.dialect != ChatDialect.REASONING) payload.put("temperature", TEMPERATURE)
        if (streaming && capabilities.dialect != ChatDialect.LEGACY) {
            payload.put("stream_options", JSONObject().put("include_usage", true))
        }
        if (tools.isNotEmpty()) {
            val functions = JSONArray()
            tools.forEach { tool ->
                val schema = JSONObject().put("name", tool.name).put("description", tool.description)
                    .put("parameters", JSONObject(tool.arguments))
                functions.put(JSONObject().put("type", "function").put("function", schema))
            }
            payload.put("tools", functions).put("tool_choice", "auto")
        }
        val encoded = limits.encode(payload, messages, capabilities, requireFullHistory = callPurpose == "agent_chat")
        val request = try {
            Request.Builder()
                .url(target)
                .apply { if (apiKey.isNotEmpty()) header("Authorization", "Bearer $apiKey") }
                .header("Accept", if (streaming) "text/event-stream, application/json" else "application/json")
                .post(encoded.toRequestBody(JSON_MEDIA_TYPE))
                .build()
        } catch (_: IllegalArgumentException) {
            throw LlmException("LLM 端点 URL 无效", kind = LlmException.Kind.CONFIGURATION)
        }
        val client = baseClient.newBuilder()
            .directIfLocal(target)
            .followRedirects(false)
            .followSslRedirects(false)
            .protocols(listOf(Protocol.HTTP_1_1))
            .connectTimeout(limits.connectMs, TimeUnit.MILLISECONDS)
            .readTimeout(0, TimeUnit.MILLISECONDS)
            .callTimeout(0, TimeUnit.MILLISECONDS)
            .build()

        val usage = ModelUsageCapture(model, callPurpose, localModel, onUsage)
        return try {
            usage.track {
                val result = withContext(Dispatchers.IO) {
                    limits.awaitResponse(timeoutMs) { progress ->
                        execute(request, client, progress, onContent, onThinking, usage)
                    }
                }
                if (tools.isEmpty() && result.toolCalls.isNotEmpty()) {
                    throw LlmException("模型返回了未请求的工具调用")
                }
                result
            }
        } catch (error: LlmException) {
            if (error.httpCode in listOf(404, 410) && onModelUnavailable != null) {
                onModelUnavailable.invoke()
                throw LlmException("指定模型或端点不可用，请在模型设置中重新选择。",
                    kind = LlmException.Kind.CONFIGURATION, httpCode = error.httpCode)
            }
            throw error
        }
    }

    private suspend fun execute(
        request: Request,
        client: OkHttpClient,
        progress: () -> Unit,
        onContent: (String) -> Unit,
        onThinking: () -> Unit,
        usage: ModelUsageCapture,
    ): LlmMessage = suspendCancellableCoroutine { continuation ->
        val call = client.newCall(request)
        continuation.invokeOnCancellation { call.cancel() }
        if (!continuation.isActive) return@suspendCancellableCoroutine

        fun reportProgress() {
            if (!continuation.isActive) throw IOException("Cancelled")
            progress()
        }

        fun transportError(error: IOException): LlmException =
            if (error is InterruptedIOException) limits.timeout(LlmException.TimeoutStage.CONNECTION)
            else LlmException("LLM 传输失败", kind = LlmException.Kind.NETWORK)

        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                continuation.resumeWith(Result.failure(transportError(e)))
            }

            override fun onResponse(call: Call, response: Response) {
                val result = try {
                    response.use {
                        if (!it.isSuccessful) throw LlmException("LLM HTTP ${it.code}", httpCode = it.code)
                        val body = it.body ?: throw LlmException("LLM 响应为空")
                        val streaming = body.contentType()?.subtype.equals("event-stream", ignoreCase = true)
                        val source = limits.source(body, streaming)
                        val content = if (streaming) {
                            parseEventStream(source, ::reportProgress, onContent, onThinking, usage)
                        } else {
                            parseNonStreamingBody(source, ::reportProgress, onContent, usage)
                        }
                        Result.success(content)
                    }
                } catch (error: LlmException) {
                    Result.failure(error)
                } catch (error: IOException) {
                    Result.failure(transportError(error))
                } catch (_: Exception) {
                    Result.failure(LlmException("LLM 响应无法解析"))
                }
                continuation.resumeWith(result)
            }
        })
    }

    private fun parseEventStream(
        source: okio.BufferedSource,
        progress: () -> Unit,
        onContent: (String) -> Unit,
        onThinking: () -> Unit,
        usage: ModelUsageCapture,
    ): LlmMessage {
        val tools = ToolCallBuffer()
        var completed = false
        val output = StringBuilder()
        val eventData = StringBuilder()
        var thinkingReported = false
        var outputBytes = 0L
        var eventBytes = 0L

        fun consumeEvent(): Boolean {
            if (eventData.isEmpty()) return false
            val data = eventData.toString().trimEnd('\n')
            eventData.clear()
            eventBytes = 0L
            if (data == DONE_EVENT) {
                completed = true
                return true
            }
            val root = try {
                JSONObject(data)
            } catch (error: JSONException) {
                throw LlmException("LLM 流式响应不是合法 JSON")
            }
            root.optJSONObject("usage")?.let { usage.observe(readUsage(it)) }
            if (!root.isNull("error")) throw LlmException("模型流式响应包含错误")
            val choices = root.optJSONArray(KEY_CHOICES) ?: return false
            for (index in 0 until choices.length()) {
                val choice = choices.optJSONObject(index) ?: continue
                if (choice.optInt("index", index) != 0) continue
                val delta = choice.optJSONObject(KEY_DELTA) ?: choice.optJSONObject(KEY_MESSAGE)
                if (tools.append(choice, delta)) progress()
                if (delta == null) continue
                val text = contentText(delta.opt(KEY_CONTENT))
                val reasoning = sequenceOf("reasoning_content", "reasoning", "analysis")
                    .mapNotNull { delta.opt(it) }
                    .any { contentText(it).isNotBlank() }
                if (text.isNotEmpty() || reasoning) progress()
                if (reasoning && !thinkingReported) {
                    thinkingReported = true
                    onThinking()
                }
                if (text.isNotEmpty()) {
                    outputBytes += text.utf8Size()
                    if (outputBytes > limits.responseBytes) limits.tooLarge()
                    output.append(text)
                    onContent(text)
                }
            }
            return false
        }

        while (true) {
            val line = source.readUtf8Line() ?: break
            if (line.isEmpty()) {
                if (consumeEvent()) break
            } else if (line.startsWith("data:")) {
                eventBytes += line.utf8Size()
                if (eventBytes > limits.responseBytes) limits.tooLarge()
                eventData.append(line.substringAfter("data:").trimStart()).append('\n')
            }
        }
        if (eventData.isNotEmpty()) consumeEvent()
        return tools.finish(output.toString(), completed)
    }

    private fun parseNonStreamingBody(
        source: okio.BufferedSource,
        progress: () -> Unit,
        onContent: (String) -> Unit,
        usage: ModelUsageCapture,
    ): LlmMessage {
        val response = Buffer()
        while (true) {
            val read = source.read(response, RESPONSE_CHUNK_BYTES)
            if (read == -1L) break
            if (read > 0) progress()
        }
        return parseContent(response.readUtf8(), usage).also { if (it.content.isNotEmpty()) onContent(it.content) }
    }

    private fun contentText(value: Any?): String = when (value) {
        is String -> value
        is JSONArray -> buildString {
            for (index in 0 until value.length()) {
                val item = value.optJSONObject(index)
                append(item?.optString("text").orEmpty())
            }
        }
        else -> ""
    }

    private fun parseContent(bodyText: String, usage: ModelUsageCapture): LlmMessage {
        val root = try {
            JSONObject(bodyText)
        } catch (error: JSONException) {
            throw LlmException("LLM 响应不是合法 JSON")
        }
        root.optJSONObject("usage")?.let { usage.observe(readUsage(it)) }
        if (!root.isNull("error")) throw LlmException("模型响应包含错误")
        val choices = root.optJSONArray(KEY_CHOICES)
            ?: throw LlmException("LLM 响应缺少 $KEY_CHOICES")
        if (choices.length() == 0) throw LlmException("LLM 响应 $KEY_CHOICES 为空")
        val message = choices.optJSONObject(0)?.optJSONObject(KEY_MESSAGE)
            ?: throw LlmException("LLM 响应缺少 $KEY_CHOICES[0].$KEY_MESSAGE")
        val content = contentText(message.opt(KEY_CONTENT))
        val tools = ToolCallBuffer()
        tools.append(choices.getJSONObject(0), message)
        return tools.finish(content, completed = true)
    }

    private fun readUsage(value: JSONObject): ProviderTokenUsage =
        ProviderTokenUsage(
            promptTokens = value.tokenCount("prompt_tokens"),
            completionTokens = value.tokenCount("completion_tokens"),
            totalTokens = value.tokenCount("total_tokens"),
        )

    private fun JSONObject.tokenCount(key: String): Long? {
        val value = opt(key) as? Number ?: return null
        val count = value.toLong()
        return count.takeIf { it >= 0 && value.toDouble().isFinite() && value.toDouble() == count.toDouble() }
    }

    companion object {
        const val TEMPERATURE = 0.3
        private const val ROLE_SYSTEM = "system"
        private const val ROLE_USER = "user"
        private val ALLOWED_ROLES = setOf("user", "assistant", "tool")
        private const val KEY_CHOICES = "choices"
        private const val KEY_MESSAGE = "message"
        private const val KEY_DELTA = "delta"
        private const val KEY_CONTENT = "content"
        private const val DONE_EVENT = "[DONE]"
        private const val RESPONSE_CHUNK_BYTES = 8_192L
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
        private val DEFAULT_CLIENT = OkHttpClient.Builder()
            .protocols(listOf(Protocol.HTTP_1_1))
            .build()

        /** Build from the shared cloud/local settings currently used throughout the app. */
        fun from(
            context: Context,
            purpose: String = "general",
            onUsage: ((ModelUsageReport) -> Unit)? = null,
        ): OpenAiCompatibleClient = ModelProvider.from(context, purpose, onUsage)
    }
}
