package com.example.qqaihelper.agent

import java.io.File
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.json.JSONException
import org.json.JSONObject
import org.json.JSONTokener

/** Reads the fixed event projection from the app-selected schedule database. */
internal class PythonEventReader(
    private val script: File,
    private val database: File,
    private val runner: PythonRunner
) {
    suspend fun listEvents(): JSONObject = readOrganizerRows(script, database, runner, "events") { events ->
        var previousId = 0L
        (0 until events.length()).all { index ->
            val row = events.optJSONObject(index) ?: return@all false
            val id = organizerInteger(row.opt("id")) ?: return@all false
            val valid = id > previousId && row.length() == 8 && row.opt("title") is String &&
                row.opt("status") is String && counts.all { (organizerInteger(row.opt(it)) ?: -1L) >= 0 }
            previousId = id
            valid
        }
    }

    private companion object {
        val counts = listOf("item_count", "schedule_count", "task_count", "task_done", "task_open")
    }
}

internal suspend fun readOrganizerRows(
    script: File,
    database: File,
    runner: PythonRunner,
    key: String,
    arguments: List<String> = emptyList(),
    validate: (org.json.JSONArray) -> Boolean
): JSONObject {
    fun reject(): Nothing = throw AgentLoopFailure("Python organizer $key query failed")
    val result = runner.run(listOf("python3", script.absolutePath, database.absolutePath) + arguments, 5_000L)
    currentCoroutineContext().ensureActive()
    if (result !is PythonResult.Completed || result.exitCode != 0) reject()
    try {
        val parser = JSONTokener(result.stdout)
        val reply = parser.nextValue() as? JSONObject ?: reject()
        while (parser.more()) if (parser.next() !in " \t\r\n") reject()
        if (reply.length() != 2 || reply.opt("ok") != true) reject()
        val rows = reply.optJSONArray(key) ?: reject()
        if (!validate(rows)) reject()
        return JSONObject().put(key, rows)
    } catch (_: JSONException) {
        reject()
    }
}

internal fun organizerInteger(value: Any?): Long? = when (value) {
    is Int -> value.toLong()
    is Long -> value
    else -> null
}
