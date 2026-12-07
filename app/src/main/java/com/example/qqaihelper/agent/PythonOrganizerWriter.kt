package com.example.qqaihelper.agent

import java.io.File
import java.io.IOException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import org.json.JSONTokener

/** Runs an app-selected writer; confirmation data and undo credentials stay off argv. */
internal class PythonOrganizerWriter(
    private val script: File,
    private val requests: File,
    private val runner: PythonRunner
) {
    suspend fun execute(database: File, payload: JSONObject): Set<Long>? {
        val request = try {
            if (!requests.isDirectory && !requests.mkdirs() && !requests.isDirectory) reject()
            File.createTempFile("organizer-", ".json", requests)
        } catch (_: IOException) {
            reject()
        }
        try {
            request.writeText(payload.toString(), Charsets.UTF_8)
            val result = runner.run(
                listOf("python3", script.absolutePath, database.absolutePath, request.absolutePath),
                5_000L
            )
            currentCoroutineContext().ensureActive()
            if (result !is PythonResult.Completed || result.exitCode != 0) reject()
            return decode(result.stdout)
        } catch (_: IOException) {
            reject()
        } finally {
            request.delete()
        }
    }

    private fun decode(stdout: String): Set<Long>? {
        try {
            val parser = JSONTokener(stdout)
            val reply = parser.nextValue() as? JSONObject ?: reject()
            while (parser.more()) if (parser.next() !in " \t\r\n") reject()
            if (reply.length() != 1 || !reply.has("item_ids")) reject()
            val value = reply.get("item_ids")
            if (value === JSONObject.NULL) return null
            val ids = value as? JSONArray ?: reject()
            return buildSet {
                for (i in 0 until ids.length()) {
                    val id = when (val raw = ids.get(i)) {
                        is Int -> raw.toLong()
                        is Long -> raw
                        else -> reject()
                    }
                    if (id <= 0L || !add(id)) reject()
                }
            }
        } catch (_: JSONException) {
            reject()
        }
    }

    private fun reject(): Nothing = throw AgentLoopFailure("Python organizer writer failed")
}
