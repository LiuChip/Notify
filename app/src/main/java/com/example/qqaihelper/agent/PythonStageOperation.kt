package com.example.qqaihelper.agent

import java.io.File
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.json.JSONException
import org.json.JSONObject
import org.json.JSONTokener

/** Runs only the fixed organizer staging script with app-owned transaction metadata. */
internal class PythonStageOperation(private val script: File, private val runner: PythonRunner) {
    suspend fun append(database: File, transactionId: String, lifecycleId: String, sequence: Int, payload: String) {
        require(sequence > 0)
        val result = runner.run(
            listOf("python3", script.absolutePath, database.absolutePath, transactionId, lifecycleId, sequence.toString(), payload),
            5_000L
        )
        currentCoroutineContext().ensureActive()
        if (result !is PythonResult.Completed || result.exitCode != 0) reject()
        val reply = try {
            val parser = JSONTokener(result.stdout)
            val value = parser.nextValue() as? JSONObject ?: reject()
            while (parser.more()) if (parser.next() !in " \t\r\n") reject()
            value
        } catch (_: JSONException) {
            reject()
        }
        if (reply.length() != 1 || reply.opt("seq") != sequence) reject()
    }

    private fun reject(): Nothing = throw AgentLoopFailure("Python stage-operation failed")
}
