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
