package com.example.qqaihelper.agent

import com.example.qqaihelper.data.Item
import com.example.qqaihelper.data.ItemType
import com.example.qqaihelper.data.ScheduleTime
import com.example.qqaihelper.reminder.ReminderRecurrence
import com.example.qqaihelper.reminder.ReminderStore.Reminder
import com.example.qqaihelper.reminder.ReminderStore.Spec
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneId
import org.json.JSONArray
import org.json.JSONObject

/** An immutable plan for a single approval. The caller compares the entire reminder
 * snapshot again inside the write transaction, including newly added reminders. */
internal data class ScheduleReminderPatch(
    val remove: List<Reminder>,
    val add: List<Spec>,
    val changes: List<ScheduleChange>,
    val operations: Set<String>,
) {
    val changed get() = remove.isNotEmpty() || add.isNotEmpty()

    companion object {
        fun plan(
            args: JSONObject, rows: List<Reminder>, after: Item, anchor: String?, now: Long, zone: ZoneId,
        ): ScheduleReminderPatch {
            val changes = requests(args, rows)
            val remove = mutableListOf<Reminder>()
            val add = mutableListOf<Spec>()
            val descriptions = mutableListOf<ScheduleChange>()
            val operations = mutableSetOf<String>()
            val targets = mutableSetOf<Long>()
            fun display(time: String, label: String?, rule: String?): String = buildString {
                val local = Instant.parse(time).atZone(zone)
                append(local.toLocalDateTime().toString().replace('T', ' '))
                if (zone.rules.getValidOffsets(local.toLocalDateTime()).size > 1) append(" ${local.offset}")
                label?.let { append(" · $it") }
                rule?.let { append(" · ${displayRecurrence(it)}") }
            }
            for (i in 0 until changes.length()) {
                val request = changes.getJSONObject(i)
                val action = request.getString("action")
                val create = action == "create"
                val cancel = action == "cancel"
                require(create != request.has("reminder_id"))
                val old = if (create) null else {
                    val id = request.getLong("reminder_id")
                    require(targets.add(id))
                    rows.singleOrNull { it.id == id && (it.status == "scheduled" || (cancel && it.status == "paused")) }
                        ?: throw SchedulePatchUnavailable("未找到该事项的可操作提醒 #$id，请重新查询。")
                }
                val scope = request.optional("scope")
                val recurring = old?.recurrenceRule != null
                if (recurring && scope == null && args.has("reminders")) {
                    throw SchedulePatchUnavailable("请先确认提醒 #${old?.id} 只改本次，还是本次及后续。")
                }
                require(scope == null || recurring && scope in setOf("this", "future"))
                val once = scope == "this"
                val before = old?.let { display(it.triggerAt, it.label, it.recurrenceRule) }
                val baseTime = old?.let { ScheduleTime.epoch(it.triggerAt) }
                if (baseTime != null && baseTime <= now && (!cancel || once)) {
                    throw SchedulePatchUnavailable("原提醒已到点，请先核对发送状态再修改。")
                }
                val next = if (once) {
                    require(!request.has("recurrence") && old?.status == "scheduled")
                    val reminder = requireNotNull(old)
                    val rule = requireNotNull(reminder.recurrenceRule)
                    val local = requireNotNull(reminder.localTime)
                    Spec(ReminderRecurrence.nextIso(requireNotNull(baseTime), rule, local, zone), reminder.label, rule, local)
                } else null
                if (cancel) {
                    require(request.keys().asSequence().all { it == "action" || it == "reminder_id" || it == "scope" })
                    remove += requireNotNull(old)
                    descriptions += ScheduleChange("取消提醒 #${old.id}", requireNotNull(before) +
                        if (once) "（仅本次）" else if (recurring) "（含后续）" else "")
                } else {
                    require(!(request.has("trigger_at") && request.has("minutes_before")))
                    require(request.has("trigger_at") || request.has("minutes_before") ||
                        request.has("label") || request.has("recurrence"))
                    val epoch = when {
                        request.has("trigger_at") -> OffsetDateTime.parse(request.getString("trigger_at")).also {
                            require(it.year in 1..9998)
                        }.toInstant().toEpochMilli()
                        request.has("minutes_before") -> {
                            val due = anchor
                                ?: throw SchedulePatchUnavailable("没有明确的事项时间，无法计算提前提醒。")
                            ScheduleTime.epoch(due) - request.getLong("minutes_before") * 60_000L
                        }
                        else -> requireNotNull(baseTime)
                    }
                    require(epoch > now)
                    if (next != null) require(epoch < ScheduleTime.epoch(next.triggerAt))
                    val rule = when (val raw = request.optional("recurrence")) {
                        null -> if (once) null else old?.recurrenceRule
                        "NONE" -> { require(!create); null }
                        else -> ReminderRecurrence.normalize(raw)
                    }
                    val label = if (!request.has("label")) old?.label else request.getString("label").also {
                        require(it.length <= 256 && it.none(Char::isISOControl))
                    }.ifBlank { null }
                    val local = if (epoch == baseTime && old?.localTime != null) old.localTime
                        else Instant.ofEpochMilli(epoch).atZone(zone).toLocalTime().toString()
                    val spec = Spec(ScheduleTime.iso(epoch), label, rule, if (rule == null) null else local)
                    if (old != null && old.triggerAt == spec.triggerAt && old.label == label &&
                        (old.recurrenceRule == rule || once)) continue
                    if (old != null) remove += old
                    val title = if (old == null) "新增提醒" else "提醒 #${old.id}"
                    val relative = if (request.has("minutes_before")) "（提前 ${request.getLong("minutes_before")} 分钟）" else ""
                    val clock = if (old != null && old.explicit && !recurring && rule == null && old.label == label &&
                        changes.length() == 1 && rows.count { it.explicit && it.status == "scheduled" } == 1) {
                        ClockChange.between(old.triggerAt, spec.triggerAt, zone, reminder = true, note = label,
                            minutesBefore = if (request.has("minutes_before")) request.getLong("minutes_before") else null)
                    } else null
                    descriptions += ScheduleChange(title, display(spec.triggerAt, label, rule) + relative +
                        if (once) "（仅本次）" else if (recurring) "（含后续）" else "", before, clock)
                    add += spec
                }
                operations += "${action}_reminder"
                if (next != null) {
                    add += next
                    descriptions += ScheduleChange("后续保留", display(next.triggerAt, next.label, next.recurrenceRule))
                }
            }
            if (add.isNotEmpty() && (after.type == ItemType.MEMO || after.done)) {
                throw SchedulePatchUnavailable("仅可为未完成的待办或日程设置提醒。")
            }
            // Only identical creates are safe to replay. Never turn an update into
            // an implicit cancellation when another reminder already occupies its slot.
            val remaining = rows.filter { it !in remove && it.status in setOf("scheduled", "paused") }
            val duplicates = add.filter { spec -> remaining.any {
                it.triggerAt == spec.triggerAt && it.label == spec.label && it.recurrenceRule == spec.recurrenceRule
            } }
            if (duplicates.isNotEmpty()) {
                if (remove.isEmpty() && duplicates.size == add.size) {
                    return ScheduleReminderPatch(emptyList(), emptyList(), emptyList(), emptySet())
                }
                throw SchedulePatchUnavailable("已有相同的提醒，请核对后再修改。")
            }
            require(add.distinct().size == add.size)
            if (after.type == ItemType.TASK && !after.done && after.dueAt == null &&
                add.isEmpty() && remaining.none { it.explicit }) {
                throw SchedulePatchUnavailable("没有截止时间的待办至少需要一条提醒。请同时指定新提醒或截止时间。")
            }
            return ScheduleReminderPatch(remove, add, descriptions, operations)
        }

        private fun requests(args: JSONObject, rows: List<Reminder>): JSONArray {
            if (args.has("reminders")) {
                require(!args.has("reminder_at") && !args.has("reminder_id"))
                return args.getJSONArray("reminders")
            }
            if (!args.has("reminder_at")) {
                require(!args.has("reminder_id"))
                return JSONArray()
            }
            val id = if (args.has("reminder_id")) args.getLong("reminder_id") else {
                val candidates = rows.filter { it.status == "scheduled" }
                if (candidates.size > 1) throw SchedulePatchUnavailable("此事项有多条提醒，请先查询并指定 reminder_id。")
                candidates.singleOrNull()?.id ?: throw SchedulePatchUnavailable("没有找到待触发的提醒。")
            }
            return JSONArray().put(JSONObject().put("action", "update").put("reminder_id", id)
                .put("trigger_at", args.getString("reminder_at")))
        }
    }
}
