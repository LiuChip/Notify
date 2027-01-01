package com.example.qqaihelper.ai

/**
 * Safe transport failure; implementations must not include endpoint URLs, credentials, or prompts
 * in the exposed message.
 */
class LlmException(
    message: String,
    cause: Throwable? = null,
    val kind: Kind = Kind.RESPONSE,
    val httpCode: Int? = null,
    val timeoutStage: TimeoutStage? = null,
    val unsupported: Unsupported? = null,
    val contextOverflow: Boolean = false,
) : Exception(message, cause) {
    enum class Kind { CONFIGURATION, NETWORK, TIMEOUT, RESPONSE, LIMIT, ATTACHMENT, CAPABILITY }
    enum class Unsupported { TEXT, TOOLS, DIALECT }
    enum class TimeoutStage { CONNECTION, FIRST_OUTPUT, IDLE, TOTAL }
}

data class LlmAttachment(val name: String, val mimeType: String, val bytes: ByteArray)

/** Metadata returned by a provider for one completed model request. Missing counts stay unknown. */
data class ProviderTokenUsage(
    val promptTokens: Long? = null,
    val completionTokens: Long? = null,
    val totalTokens: Long? = null,
)

/** Safe accounting event. It contains no endpoint, credential, prompt, or response text. */
data class ModelUsageReport(
    val model: String,
    val purpose: String,
    val provider: String,
    val success: Boolean,
    val tokens: ProviderTokenUsage? = null,
)

data class LlmMessage(
    val role: String,
    val content: String,
    val toolCalls: List<ToolCall> = emptyList(),
    val toolCallId: String? = null,
    val attachments: List<LlmAttachment> = emptyList(),
)

/** Single-turn and multi-turn model transport shared by cloud and local providers. */
interface LlmClient {
    /** timeoutMs limits only the wait until the first model output, not total generation duration. */
    suspend fun complete(system: String, user: String, timeoutMs: Long): String

    /**
     * Multi-turn chat. Basic test/fallback clients can implement single-turn completion; production
     * OpenAI-compatible clients override this to preserve individual role boundaries.
     */
    suspend fun completeConversation(
        system: String,
        messages: List<LlmMessage>,
        timeoutMs: Long,
        onContent: (String) -> Unit = {},
        onThinking: () -> Unit = {},
    ): String {
        if (messages.any { it.attachments.isNotEmpty() }) {
            throw LlmException("当前客户端仅支持文本，无法发送附件。", kind = LlmException.Kind.ATTACHMENT)
        }
        val flattened = messages.joinToString("\n\n") { "${it.role}: ${it.content}" }
        return complete(system, flattened, timeoutMs).also(onContent)
    }

    /** A text-only client must never pretend it dispatched a function. */
    suspend fun completeAgent(
        system: String,
        messages: List<LlmMessage>,
        tools: List<com.example.qqaihelper.agent.ToolDescription>,
        timeoutMs: Long,
        onContent: (String) -> Unit = {},
        onThinking: () -> Unit = {},
    ): LlmMessage {
        if (tools.isNotEmpty()) throw LlmException("当前客户端不支持工具调用")
        return LlmMessage("assistant", completeConversation(system, messages, timeoutMs, onContent, onThinking))
    }
}
