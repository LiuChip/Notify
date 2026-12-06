package com.example.qqaihelper.filter

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/** One model decision aligned to the original input position. */
data class GenericResult(
    val index: Int,
    val keep: Boolean,
    val reason: String
)

/** Parses generic-filter output; every malformed or ambiguous decision defaults to keep. */
object GenericFilterParser {
    fun parse(raw: String, count: Int): List<GenericResult> {
        require(count >= 0) { "count must not be negative" }
        val defaults = List(count) { GenericResult(it, true, "") }
        val results = try {
            val root = JSONObject(raw)
            val rawResults = root.get("results")
            rawResults as? JSONArray ?: return defaults
        } catch (_: JSONException) {
            return defaults
        } catch (_: RuntimeException) {
            return defaults
        }

        val entriesByIndex = mutableMapOf<Int, MutableList<JSONObject?>>()
        for (position in 0 until results.length()) {
            val entry = results.opt(position) as? JSONObject ?: continue
            val indexValue = entry.opt("i") ?: continue
            val index = try {
                val parsed = entry.getInt("i")
                parsed.takeIf { indexValue is Number && indexValue.toDouble() == parsed.toDouble() }
            } catch (_: JSONException) {
                null
            } ?: continue
            if (index !in 0 until count) continue
            entriesByIndex.getOrPut(index) { mutableListOf() }.add(entry)
        }

        return defaults.mapIndexed { index, fallback ->
            val entries = entriesByIndex[index] ?: return@mapIndexed fallback
            if (entries.size != 1) return@mapIndexed fallback
            val entry = entries.single() ?: return@mapIndexed fallback
            val keepValue = entry.opt("keep") as? Boolean ?: return@mapIndexed fallback
            val reasonValue = entry.opt("reason")
            if (reasonValue != null && reasonValue !== JSONObject.NULL && reasonValue !is String) {
                return@mapIndexed fallback
            }
            if (keepValue) {
                GenericResult(index, true, reasonValue as? String ?: "")
            } else {
                val reason = reasonValue as? String ?: return@mapIndexed fallback
                GenericResult(index, false, reason)
            }
        }
    }
}
