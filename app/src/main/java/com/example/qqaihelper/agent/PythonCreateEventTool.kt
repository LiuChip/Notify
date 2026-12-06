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
        val expected = title.trim()
        if (expected.isEmpty() || expected.length > 200 || expected.any(Char::isISOControl) ||
            (eventId != null && eventId <= 0)
        ) reject(kind)
        val fields = mutableMapOf<String, Any>("title" to expected)
        if (eventId != null) fields["event_id"] = eventId
        validate(kind, JSONObject(fields).put("title", title), fields)
        return expected
    }

    suspend fun validateGrouping(kind: String, fields: Map<String, Any>) {
        require(kind == "attach_item" || kind == "detach_item")
        validate(kind, JSONObject(fields), fields)
    }

    suspend fun validateSplit(eventId: Long) {
        if (eventId <= 0) reject("split_event")
        val fields = mapOf("event_id" to eventId)
        validate("split_event", JSONObject(fields), fields)
    }

    private suspend fun validate(kind: String, request: JSONObject, fields: Map<String, Any>) {
        fun reject(): Nothing = reject(kind)
        val result = runner.run(listOf("python3", script.absolutePath, request.toString()), TIMEOUT_MS)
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
        if (reply.length() != 2 || reply.opt("ok") != true ||
            operation.length() != fields.size + 1 || operation.opt("kind") != kind ||
            fields.any { (key, expected) ->
                val actual = operation.opt(key)
                if (expected is Long && actual is Int) actual.toLong() != expected else actual != expected
            }
        ) reject()
    }

    private fun reject(kind: String): Nothing =
        throw AgentLoopFailure("Python ${kind.replace('_', '-')} proposal failed")

    private companion object {
        const val TIMEOUT_MS = 5_000L
    }
}
