package com.example.qqaihelper.agent

import java.io.File
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.json.JSONException
import org.json.JSONObject
import org.json.JSONTokener

/** Converts one fixed Python tool reply into a title; staging remains app-owned. */
internal class PythonCreateEventTool(private val script: File, private val runner: PythonRunner) {
    suspend fun proposeTitle(title: String): String {
        val expected = title.trim()
        if (expected.isEmpty() || expected.length > 200 || expected.any(Char::isISOControl)) reject()
        val request = JSONObject().put("title", title).toString()
        val result = runner.run(listOf("python3", script.absolutePath, request), TIMEOUT_MS)
        currentCoroutineContext().ensureActive()
        if (result !is PythonResult.Completed || result.exitCode != 0) reject()
        val reply = try {
            val parser = JSONTokener(result.stdout)
            val value = parser.nextValue() as? JSONObject ?: reject()
            if (generateSequence { if (parser.more()) parser.next() else null }.any { it !in " \t\r\n" }) reject()
            value
        } catch (_: JSONException) {
            reject()
        }
        val operation = reply.optJSONObject("operation") ?: reject()
        if (reply.length() != 2 || reply.opt("ok") != true || operation.length() != 2 ||
            operation.opt("kind") != "create_event" || operation.opt("title") != expected
        ) reject()
        return expected
    }

    private fun reject(): Nothing = throw AgentLoopFailure("Python create-event proposal failed")

    private companion object {
        const val TIMEOUT_MS = 5_000L
    }
}
