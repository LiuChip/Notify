package com.example.qqaihelper.tools

/** Tracks execution failures and saves manual repairs for separate approval. */
class ToolRecovery(private val repository: ToolRepository) {
    enum class FailureReason { EXECUTION_FAILED, SAMPLE_MISMATCH }
    enum class ExecutionState { ACTIVE, STALE }

    fun saveManualRepair(toolId: Long, source: String): ToolRepository.Tool {
        require(source.isNotBlank() && source.none { it.isISOControl() && it !in "\n\r\t" }) {
            "Repair source cannot be displayed safely"
        }
        require(source.length <= ToolRepository.MAX_REVIEW_SOURCE_BYTES &&
            source.toByteArray(Charsets.UTF_8).size <= ToolRepository.MAX_REVIEW_SOURCE_BYTES) {
            "Repair source is outside the review size limit"
        }
        val predecessor = repository.get(toolId) ?: throw NoSuchElementException("Unknown tool: $toolId")
        check(!predecessor.builtin) { "Built-in tools cannot be edited" }
        return repository.createReplacement(toolId, predecessor.extensions, predecessor.description, source)
    }

    fun deleteLineage(toolId: Long, expectedVersionCount: Int? = null): Int =
        repository.deleteThirdPartyLineage(toolId, expectedVersionCount)

    fun recordFailure(toolId: Long, reason: FailureReason): ExecutionState {
        val status = repository.recordThirdPartyFailure(toolId, reason.name.lowercase())
        return if (status == null || status == ToolRepository.STATUS_STALE) {
            ExecutionState.STALE
        } else {
            ExecutionState.ACTIVE
        }
    }

    fun recordSuccess(toolId: Long): ExecutionState =
        if (repository.recordThirdPartySuccess(toolId) == null) {
            ExecutionState.STALE
        } else {
            ExecutionState.ACTIVE
        }
}
