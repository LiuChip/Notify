package com.example.qqaihelper.tools

import com.example.qqaihelper.agent.PythonResult
import java.io.File
import java.security.MessageDigest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** Evaluates local sample runs. Automatic checks never select imported tools. */
internal class ToolHealthChecker(private val repository: ToolRepository) {
    enum class Status { HEALTHY, STALE, UNKNOWN }

    data class Observation(
        val expectedSha256: String,
        val output: PythonResult,
        val storedSample: ToolRepository.HealthSample? = null,
    )

    /** A null result means the optional runtime was absent and no check was attempted. */
    suspend fun checkStoredSamples(run: suspend (ToolRepository.Tool, File) -> PythonResult?): Map<Long, Status> =
        check { tool ->
            val sample = repository.builtInHealthSample(tool.id) ?: return@check null
            val result = run(tool, sample.file) ?: return@check null
            Observation(sample.expectedSha256, result, sample)
        }

    suspend fun check(observe: suspend (ToolRepository.Tool) -> Observation?): Map<Long, Status> =
        withContext(Dispatchers.IO) {
            buildMap {
                for (tool in repository.listByLru()) {
                    if (!tool.builtin || tool.status != ToolRepository.STATUS_NORMAL) continue
                    currentCoroutineContext().ensureActive()
                    val observation = observe(tool)
                    currentCoroutineContext().ensureActive()
                    val output = observation?.output as? PythonResult.Completed
                    val validDigest = observation != null && SHA256.matches(observation.expectedSha256)
                    val status = if (!validDigest) {
                        Status.UNKNOWN
                    } else {
                        val completed = output
                        val executionSucceeded = completed != null && completed.exitCode == 0
                        val hashMatched = executionSucceeded &&
                            sha256(completed!!.stdout) == observation.expectedSha256
                        val recorded = repository.recordBuiltInHealth(
                            tool, observation.storedSample, hashMatched, executionSucceeded,
                        )
                        val currentStatus = repository.get(tool.id)?.status
                        when {
                            !recorded -> Status.UNKNOWN
                            hashMatched -> Status.HEALTHY
                            currentStatus == ToolRepository.STATUS_STALE -> Status.STALE
                            executionSucceeded && recorded -> Status.STALE
                            else -> Status.UNKNOWN
                        }
                    }
                    put(tool.id, status)
                }
            }
        }

    private fun sha256(text: String): String = MessageDigest.getInstance("SHA-256")
        .digest(text.toByteArray(Charsets.UTF_8))
        .joinToString("") { "%02x".format(it.toInt() and 0xff) }

    private companion object {
        val SHA256 = Regex("[a-f0-9]{64}")
    }
}
