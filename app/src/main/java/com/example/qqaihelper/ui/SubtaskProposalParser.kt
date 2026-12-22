package com.example.qqaihelper.ui

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONTokener

/** Parses title-only model output so model-generated dates cannot enter task data. */
internal object SubtaskProposalParser {
    fun parse(raw: String): List<String> {
        require(raw.toByteArray(Charsets.UTF_8).size <= MAX_BYTES)
        val output = raw.trim()
        val json = if (output.startsWith("\u0060\u0060\u0060")) {
            val lineEnd = output.indexOf('\n')
            require(lineEnd > 0)
            require(output.substring(3, lineEnd).trim().let { it.isEmpty() || it.equals("json", ignoreCase = true) })
            val fenceEnd = output.lastIndexOf("\u0060\u0060\u0060")
            require(fenceEnd > lineEnd && output.substring(fenceEnd + 3).isBlank())
            output.substring(lineEnd + 1, fenceEnd).trim()
        } else output
        val tokener = JSONTokener(json)
        val values = try {
            val parsed = tokener.nextValue()
            require(tokener.nextClean() == '\u0000')
            parsed as? JSONArray ?: throw IllegalArgumentException("Expected a JSON array")
        } catch (error: JSONException) {
            throw IllegalArgumentException("Invalid subtask proposal", error)
        }
        require(values.length() in 2..MAX_STEPS)
        val titles = (0 until values.length()).map { index ->
            require(values.opt(index) is String)
            values.getString(index).trim().also { require(isValidTitle(it)) }
        }
        require(titles.map(String::lowercase).distinct().size == titles.size)
        return titles
    }

    fun isValidTitle(title: String): Boolean = title.length in 1..80 && title.none(Char::isISOControl)

    private const val MAX_BYTES = 16 * 1024
    private const val MAX_STEPS = 12
}
