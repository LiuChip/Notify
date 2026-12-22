package com.example.qqaihelper.ai

/** Wire options within the chat completions API. Never reinterpret another API as chat. */
enum class ChatDialect { STANDARD, REASONING, LEGACY, UNSUPPORTED }

/** Nullable features are unspecified. Media always requires explicit confirmation before sending. */
data class ProviderCapabilities(
    val imageInput: Boolean = false,
    val fileInput: Boolean = false,
    val textInput: Boolean = true,
    val toolCalling: Boolean? = null,
    val streaming: Boolean? = null,
    val reasoning: Boolean? = null,
    val dialect: ChatDialect = ChatDialect.STANDARD,
    val contextTokens: Int? = null,
    val outputTokens: Int? = null,
) {
    fun supports(mimeType: String): Boolean =
        when {
            mimeType.startsWith("image/") -> imageInput
            else -> fileInput
        }

    companion object {
        val TEXT_ONLY = ProviderCapabilities()
    }
}
