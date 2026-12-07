package com.example.qqaihelper.agent

import java.io.File
import com.example.qqaihelper.data.ScheduleTime
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.json.JSONException
import org.json.JSONTokener

/** Runs the fixed app-owned begin script. Model tool arguments never reach this adapter. */
internal class PythonBeginTransaction(
    private val script: File,
    private val rollbackScript: File,
    private val runner: PythonRunner
) {
    suspend fun begin(database: File, request: ChangeTransactionStore.BeginRequest): String {
        val transactionId = request.transactionId
        val lifecycleId = request.lifecycleId
        val createdAt = request.createdAt
        if (!UUID.matches(transactionId) || !UUID.matches(lifecycleId) || !validUtc(createdAt)) reject()
        val expectedPath = database.absolutePath
        val result = runner.run(
            listOf("python3", script.absolutePath, expectedPath, transactionId, lifecycleId, createdAt),
            TIMEOUT_MS
        )
        currentCoroutineContext().ensureActive()
        if (result !is PythonResult.Completed || result.exitCode != 0) reject()
        val reply = try {
            val parser = JSONTokener(result.stdout)
            val value = parser.nextValue() as? org.json.JSONObject ?: reject()
            if (generateSequence { if (parser.more()) parser.next() else null }.any { it !in " \t\r\n" }) reject()
            value
        } catch (_: JSONException) {
            reject()
        }
        if (reply.length() != 1 || reply.opt("transaction_id") != transactionId) reject()
        return transactionId
    }

    suspend fun rollback(database: File, transactionId: String, lifecycleId: String, rolledBackAt: String): Boolean {
        if (!UUID.matches(transactionId) || !UUID.matches(lifecycleId) || !validUtc(rolledBackAt)) rejectRollback()
        val result = runner.run(
            listOf("python3", rollbackScript.absolutePath, database.absolutePath, transactionId, lifecycleId, rolledBackAt),
            TIMEOUT_MS
        )
        currentCoroutineContext().ensureActive()
        if (result !is PythonResult.Completed || result.exitCode != 0) rejectRollback()
        val reply = try {
            val parser = JSONTokener(result.stdout)
            val value = parser.nextValue() as? org.json.JSONObject ?: rejectRollback()
            if (generateSequence { if (parser.more()) parser.next() else null }.any { it !in " \t\r\n" }) rejectRollback()
            value
        } catch (_: JSONException) {
            rejectRollback()
        }
        if (reply.length() != 1 || reply.opt("rolled_back") !is Boolean) rejectRollback()
        return reply.getBoolean("rolled_back")
    }

    private fun validUtc(value: String): Boolean = try {
        ScheduleTime.iso(java.time.Instant.parse(value).toEpochMilli()) == value
    } catch (_: RuntimeException) { false }

    private fun reject(): Nothing = throw AgentLoopFailure("Python begin-transaction failed")
    private fun rejectRollback(): Nothing = throw AgentLoopFailure("Python rollback-transaction failed")

    private companion object {
        const val TIMEOUT_MS = 5_000L
        val UUID = Regex("^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[1-8][0-9a-fA-F]{3}-[89aAbB][0-9a-fA-F]{3}-[0-9a-fA-F]{12}$")
    }
}
