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
    suspend fun listEvents(): JSONObject {
        fun reject(): Nothing = throw AgentLoopFailure("Python event listing failed")
        val result = runner.run(listOf("python3", script.absolutePath, database.absolutePath), 5_000L)
        currentCoroutineContext().ensureActive()
        if (result !is PythonResult.Completed || result.exitCode != 0) reject()
        try {
            val parser = JSONTokener(result.stdout)
            val reply = parser.nextValue() as? JSONObject ?: reject()
            while (parser.more()) if (parser.next() !in " \t\r\n") reject()
            if (reply.length() != 2 || reply.opt("ok") != true) reject()
            val events = reply.optJSONArray("events") ?: reject()
            var previousId = 0L
            for (index in 0 until events.length()) {
                val row = events.optJSONObject(index) ?: reject()
                val id = integer(row.opt("id")) ?: reject()
                if (id <= previousId || row.length() != 8 || row.opt("title") !is String ||
                    row.opt("status") !is String || counts.any { (integer(row.opt(it)) ?: -1L) < 0 }
                ) reject()
                previousId = id
            }
            return JSONObject().put("events", events)
        } catch (_: JSONException) {
            reject()
        }
    }

    private fun integer(value: Any?): Long? = when (value) {
        is Int -> value.toLong()
        is Long -> value
        else -> null
    }

    private companion object {
        val counts = listOf("item_count", "schedule_count", "task_count", "task_done", "task_open")
    }
}
