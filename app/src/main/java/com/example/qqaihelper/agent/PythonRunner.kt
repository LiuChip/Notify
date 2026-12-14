package com.example.qqaihelper.agent

/** App-owned Python execution boundary. Calendar model output is never passed here. */
interface PythonRunner {
    suspend fun run(argv: List<String>, timeoutMs: Long): PythonResult
}

sealed interface PythonResult {
    data class Completed(val exitCode: Int, val stdout: String, val stderr: String) : PythonResult
    data object Unavailable : PythonResult
    data object TimedOut : PythonResult
    data object OutputLimitExceeded : PythonResult
}

/** Fixed operation labels only. Child output and paths can contain private data. */
internal fun PythonResult.organizerOutput(operation: String): String {
    val reason = when (this) {
        PythonResult.Unavailable -> "unavailable"
        PythonResult.TimedOut -> "timeout"
        PythonResult.OutputLimitExceeded -> "output limit"
        is PythonResult.Completed -> if (exitCode == 0) return stdout else "exit $exitCode"
    }
    throw AgentLoopFailure("Python $operation failed ($reason)")
}
