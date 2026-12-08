package com.example.qqaihelper.agent

import com.example.qqaihelper.data.ItemType
import com.example.qqaihelper.data.ScheduleTime
import java.io.File
import org.json.JSONObject

private fun validOrganizerTimestamp(value: Any?): Boolean =
    value is String && runCatching {
        ScheduleTime.iso(ScheduleTime.epoch(value)) == value
    }.getOrDefault(false)

internal class PythonItemReader(
    private val visibleScript: File,
    private val effectiveScript: File,
    private val database: File,
    private val runner: PythonRunner,
    private val similarScript: File? = null
) {
    suspend fun listVisible(filters: JSONObject): JSONObject = read(visibleScript, filters.toString())

    suspend fun queryEffective(now: Long): JSONObject = read(effectiveScript, ScheduleTime.iso(now))

    suspend fun findSimilar(itemId: Long): JSONObject? =
        similarScript?.let { read(it, itemId.toString()) }

    private suspend fun read(script: File, argument: String): JSONObject =
        readOrganizerRows(script, database, runner, "items", listOf(argument)) { items ->
            val ids = HashSet<Long>()
            (0 until items.length()).all { index ->
                val row = items.optJSONObject(index) ?: return@all false
                val id = organizerInteger(row.opt("id")) ?: return@all false
                val eventId = row.opt("event_id")
                val type = row.opt("type")
                val due = row.opt("due") as? String ?: return@all false
                val isEffectiveQuery = script == effectiveScript
                val nextOccurrence = row.opt("next_occurrence")
                val recurrenceRule = row.opt("rrule")
                row.length() == (if (isEffectiveQuery) 8 else 6) && id > 0 && ids.add(id) && row.opt("title") is String &&
                    (eventId === JSONObject.NULL || (organizerInteger(eventId) ?: 0) > 0) &&
                    ItemType.entries.any { it.name == type } && row.opt("done") is Boolean &&
                    (!isEffectiveQuery ||
                        (nextOccurrence === JSONObject.NULL || validOrganizerTimestamp(nextOccurrence))) &&
                    (!isEffectiveQuery || recurrenceRule === JSONObject.NULL || recurrenceRule is String) &&
                    validOrganizerTimestamp(due)
            }
        }
}
