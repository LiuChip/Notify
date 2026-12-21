package com.example.qqaihelper.ai

import com.example.qqaihelper.data.Decision
import com.example.qqaihelper.data.Action
import com.example.qqaihelper.data.ItemType
import com.example.qqaihelper.data.ScheduleTime
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import org.json.JSONTokener

/** Strict 0..N decision contract used for one notification containing several items. */
object DecisionBatchParser {
    fun parse(raw: String, allowLegacySingle: Boolean = false): List<Decision> {
        val tokener = JSONTokener(raw.trim())
        val root = try { tokener.nextValue() } catch (_: JSONException) {
            throw DecisionParseException("通知决策不是合法 JSON")
        }
        while (true) {
            val c = tokener.next()
            if (c == '\u0000') break
            if (!c.isWhitespace()) throw DecisionParseException("JSON 后有额外正文")
        }
        val array = when {
            root is JSONArray -> root
            root is JSONObject && root.has("decisions") -> {
                if (root.length() != 1) throw DecisionParseException("决策对象包含未知字段")
                root.optJSONArray("decisions") ?: throw DecisionParseException("decisions 必须是数组")
            }
            root is JSONObject && allowLegacySingle -> JSONArray().put(root)
            else -> throw DecisionParseException("批量决策必须是 JSON 数组或带 decisions 的对象")
        }
        if (array.length() > 32) throw DecisionParseException("一条通知最多拆分 32 个候选")
        return buildList {
            for (index in 0 until array.length()) {
                val value = array.opt(index)
                if (value !is JSONObject) throw DecisionParseException("候选 $index 不是 JSON object")
                val start = value.remove("start_at")
                val decision = DecisionParser.parse(value.toString())
                if (start == null || start === JSONObject.NULL) add(decision)
                else {
                    val end = decision.dueText
                    val valid = start is String && end != null && decision.action == Action.CREATE &&
                        decision.type == ItemType.SCHEDULE && validTime(start) && validTime(end) && start < end
                    if (valid) add(decision.copy(windowStart = start as String))
                    else add(decision.copy(confidence = minOf(0.69, decision.confidence),
                        dueText = null, reason = decision.reason + "；时段不明确，请核对"))
                }
            }
        }
    }

    private fun validTime(value: String) = ScheduleTime.PATTERN.matches(value) &&
        runCatching { ScheduleTime.iso(ScheduleTime.epoch(value)) == value }.getOrDefault(false)
}
