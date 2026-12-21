package com.example.qqaihelper.ai

/** Explicit endpoint overrides. OpenAI-compatible URLs alone do not imply media support. */
data class ProviderCapabilities(
    val imageInput: Boolean = false,
    val fileInput: Boolean = false,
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
