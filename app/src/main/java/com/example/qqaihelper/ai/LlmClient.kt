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
) : Exception(message, cause) {
    enum class Kind { CONFIGURATION, NETWORK, TIMEOUT, RESPONSE, LIMIT }
    enum class TimeoutStage { CONNECTION, FIRST_OUTPUT, IDLE, TOTAL }
}

data class LlmMessage(
    val role: String,
    val content: String,
    val toolCalls: List<ToolCall> = emptyList(),
    val toolCallId: String? = null,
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
