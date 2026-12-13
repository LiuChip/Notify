package com.example.qqaihelper.tools

/** Selects an unambiguous, executable document tool for one extension. */
class FormatRouter(
    private val repository: ToolRepository,
    private val includeBuiltins: Boolean,
    private val includeThirdParty: Boolean = false,
) {
    fun route(extension: String): ToolRepository.Tool? {
        val normalized = extension.trim().removePrefix(".").lowercase()
        if (normalized.isEmpty()) return null
        val candidates = repository.listByLru().filter {
                it.status == ToolRepository.STATUS_NORMAL &&
                (includeBuiltins || !it.builtin) &&
                (includeThirdParty || it.builtin) &&
                normalized in it.extensions
        }
        if (candidates.size > 1) throw AmbiguousDocumentToolException(normalized)
        return candidates.singleOrNull()
    }
}
