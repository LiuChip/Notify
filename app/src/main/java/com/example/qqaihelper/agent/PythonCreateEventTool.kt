package com.example.qqaihelper.agent

import java.io.File
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.json.JSONException
import org.json.JSONObject
import org.json.JSONTokener

/** Converts one fixed Python tool reply into a title; staging remains app-owned. */
internal class PythonCreateEventTool(private val script: File, private val runner: PythonRunner) {
    suspend fun proposeTitle(title: String): String = propose(title, null)

    suspend fun proposeRename(eventId: Long, title: String): String = propose(title, eventId)

    private suspend fun propose(title: String, eventId: Long?): String {
        val kind = if (eventId == null) "create_event" else "rename_event"
        fun reject(): Nothing = throw AgentLoopFailure("Python ${kind.replace('_', '-')} proposal failed")
        val expected = title.trim()
        if (expected.isEmpty() || expected.length > 200 || expected.any(Char::isISOControl) ||
            (eventId != null && eventId <= 0)
        ) reject()
        val request = JSONObject().put("title", title).put("event_id", eventId).toString()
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
        val returnedId = when (val value = operation.opt("event_id")) {
            is Int -> value.toLong()
            is Long -> value
            else -> null
        }
        if (reply.length() != 2 || reply.opt("ok") != true ||
            operation.length() != (if (eventId == null) 2 else 3) ||
            operation.opt("kind") != kind || operation.opt("title") != expected || returnedId != eventId
        ) reject()
        return expected
    }

    private companion object {
        const val TIMEOUT_MS = 5_000L
    }
}
