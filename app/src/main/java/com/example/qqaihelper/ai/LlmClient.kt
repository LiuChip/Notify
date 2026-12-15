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
) : Exception(message, cause) {
    enum class Kind { CONFIGURATION, NETWORK, TIMEOUT, RESPONSE }
}

data class LlmMessage(val role: String, val content: String)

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
}
