package com.example.qqaihelper.agent

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Placeholder until the verified Termux bootstrap is integrated. */
class TermuxPythonRunner : PythonRunner {
    override suspend fun run(argv: List<String>, timeoutMs: Long): PythonResult {
        currentCoroutineContext().ensureActive()
        return PythonResult.Unavailable
    }
}
