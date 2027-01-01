package com.example.qqaihelper.agent

import com.example.qqaihelper.data.ScheduleTime
import com.example.qqaihelper.data.inTransaction
import com.example.qqaihelper.reminder.ReminderNotifier
import com.example.qqaihelper.reminder.ReminderRecoveryStore
import com.example.qqaihelper.reminder.ReminderScheduler
import com.example.qqaihelper.reminder.ReminderStore
import java.time.ZoneId
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.json.JSONArray
import org.json.JSONObject

internal class SchedulePatchUnavailable(message: String) : IllegalArgumentException(message)

private fun reminderSchema(): JSONObject {
    fun string(description: String) = JSONObject().put("type", "string").put("description", description)
    fun integer(min: Int, max: Long) = JSONObject().put("type", "integer").put("minimum", min).put("maximum", max)
    return JSONObject().put("type", "object").put("additionalProperties", false)
        .put("required", JSONArray().put("action"))
        .put("properties", JSONObject()
            .put("action", string("新增、替换或取消单条提醒").put("enum", JSONArray(listOf("create", "update", "cancel"))))
            .put("reminder_id", integer(1, 9007199254740991L).put("description", "update 和 cancel 必填，create 不传"))
            .put("trigger_at", string("带时区的 ISO-8601 时间，不能和 minutes_before 同传"))
            .put("minutes_before", integer(0, 5256000).put("description", "基于修改后的事项时间计算提前分钟数，此次保存为固定时间"))
            .put("label", string("省略保留，空串清除标签").put("maxLength", 256))
            .put("recurrence", string("FREQ=DAILY、FREQ=WEEKLY;BYDAY=MO、FREQ=MONTHLY;BYMONTHDAY=15 或 NONE"))
            .put("scope", string("操作循环提醒须明确 this 仅本次或 future 本次及后续")
                .put("enum", JSONArray(listOf("this", "future")))))
}

internal fun ChatCapabilities.updateScheduleTool() = function(
    "update_schedule",
    "按 item_id 更新一条事项和指定提醒，省略的字段不变。改提醒先查 list_reminders。多条变更放同一 reminders 数组，只确认一次。",
    id("item_id"), field("title", "标题，最多 50 字", false), field("content", "正文，空串清空", false),
    field("type", "task、schedule 或 memo", false), field("done", "完成状态", false, "boolean"),
    field("event_id", "用 query_schedule 的 group_keyword 查目标分组编号", false, "integer"),
    field("remove_from_event", "移出分组时传 true，与 event_id 互斥", false, "boolean"),
    field("start_date", "YYYY-MM-DD", false), field("start_time", "HH:mm", false),
    field("end_date", "全天或跨日的结束日期 YYYY-MM-DD，含当天", false),
    field("all_day", "是否全天", false, "boolean"), field("clear_due", "清空截止时间时传 true", false, "boolean"),
    field("recurrence", "事项循环规则，NONE 取消循环", false),
    field("scope", "修改循环事项时须明确 this 仅本次或 future 本次及后续", false),
    field("reminder_id", "单条替换时的原提醒编号", false, "integer"),
    field("reminder_at", "替换已有提醒的带时区 ISO-8601 时间，不与 reminders 同传", false),
    Field("reminders", false, "array", "每个操作只针对一条提醒。不能重复指定同一编号。", reminderSchema()),
) { updateSchedule(it) }

/** Legacy tool names use exactly the same consent, freshness and commit path. */
internal suspend fun ChatCapabilities.updateFromReminderTool(args: JSONObject, action: String): JSONObject {
    val change = JSONObject(args.toString()).put("action", action)
    val itemId = if (action == "create") {
        change.remove("item_id")
        args.getLong("item_id")
    } else {
        val old = ReminderStore.get(graph.helper.readableDatabase, args.getLong("reminder_id"))
            ?: return unavailable("未找到该提醒，请重新查询。")
        if (old.recurrenceRule != null) change.put("scope", "future")
        old.itemId
    }
    return updateSchedule(JSONObject().put("item_id", itemId).put("reminders", JSONArray().put(change)))
}

private val REMINDER_FIELDS = setOf("reminders", "reminder_at", "reminder_id")

private suspend fun ChatCapabilities.updateSchedule(args: JSONObject): JSONObject = try {
    executeSchedulePatch(args)
} catch (rejected: SchedulePatchUnavailable) {
    unavailable(rejected.message ?: "无法完成此修改，请重新查询。")
}

private suspend fun ChatCapabilities.executeSchedulePatch(args: JSONObject): JSONObject {
    val edit = args.keys().asSequence().any { it != "item_id" && it !in REMINDER_FIELDS }
    val reminders = REMINDER_FIELDS.any(args::has)
    require(edit || reminders)
    policy.requireUpdate(edit, reminders)
    val id = args.getLong("item_id")
    val db = graph.helper.writableDatabase
    val original = graph.items.get(id)?.takeIf { it.deletedAt == null && it.mergedInto == null }
        ?: return unavailable("未找到可操作的条目。")
    val zone = ZoneId.systemDefault()
    val item = if (edit) ScheduleItemPatch.plan(graph, original, args, zone) else null
    val after = item?.after ?: original
    val event = original.eventId?.let(graph.events::getSummary)
    val anchor = if (item == null) ScheduleItemPatch.reminderAnchor(original, event, zone) else item.reminderAnchor(zone)
    val rows = ReminderStore.list(db, id)
    val alarms = ScheduleReminderPatch.plan(args, rows, after, anchor, graph.clock.now(), zone)
    val changeItem = item?.changed == true
    if (!changeItem && !alarms.changed) return receipt("unchanged", "事项和提醒没有变化。")
    if (!changeItem && alarms.add.isNotEmpty() && !ReminderStore.eligible(db, id)) {
        return unavailable("仅可为未完成且未归档的待办或日程设置提醒。")
    }

    val subject = when {
        changeItem && alarms.changed -> "修改事项和提醒？"
        changeItem -> "修改这条事项？"
        alarms.add.isEmpty() -> "取消本地提醒？"
        alarms.remove.isEmpty() -> "设置本地提醒？"
        else -> "修改本地提醒？"
    }
    val review = ScheduleReview(subject, original.title, id, buildList {
        if (changeItem) addAll(checkNotNull(item).changes)
        else add(ScheduleChange("事项时间不变", original.timeLabel(zone).replace('T', ' ')))
        addAll(alarms.changes)
        if (changeItem && after.done && !original.done && rows.any { it.status == "scheduled" }) {
            add(ScheduleChange("提醒", "完成后将停止此事项的提醒。"))
        }
    })
    val operation = if (changeItem) "update_schedule" else alarms.operations.first()
    if (!approve(operation, subject, review.summary, related = alarms.operations, review = review)) return declined()

    val context = graph.appContextValue
    val coroutine = currentCoroutineContext()
    val affected = linkedSetOf(id)
    val additions = mutableListOf<ReminderStore.Reminder>()
    val refusal = db.inTransaction {
        coroutine.ensureActive()
        policy.requireUpdate(edit, reminders)
        val now = graph.clock.now()
        if (ZoneId.systemDefault() != zone || graph.items.get(id) != original ||
            original.eventId?.let(graph.events::getSummary) != event || item?.stillCurrent() == false ||
            ReminderStore.list(db, id) != rows ||
            alarms.add.any { ScheduleTime.epoch(it.triggerAt) <= now } ||
            alarms.remove.any { it.status == "scheduled" && ScheduleTime.epoch(it.triggerAt) <= now }
        ) {
            return@inTransaction receipt(if (changeItem) "changed" else "unchanged",
                "确认期间事项、提醒或时间已变化，未操作。请重新查询。")
        }
        if (alarms.add.isNotEmpty() && !ReminderNotifier.canNotify(context)) {
            return@inTransaction receipt("permission_denied", "设备已关闭通知或日程提醒渠道，未修改事项或提醒。请先允许通知。")
        }
        alarms.remove.forEach { check(ReminderStore.cancel(db, it.id)) }
        if (changeItem) {
            checkNotNull(item).save(now, alarms.add)
            item.continuationId?.let(affected::add)
        } else {
            alarms.add.forEach { ReminderStore.create(db, id, it) }
        }
        val finalRows = ReminderStore.list(db, id)
        val previousIds = rows.mapTo(hashSetOf()) { it.id }
        additions += finalRows.filter { it.explicit && it.id !in previousIds && it.status == "scheduled" }.sortedBy { it.id }
        check(additions.size == alarms.add.size)
        if (changeItem) {
            // Converting the old automatic alarm into a fixed reminder is a replacement,
            // even if saving a different deadline would normally create a new alarm.
            val previous = original.nextOccurrence ?: original.dueAt
            val suppressed = rows.any {
                !it.explicit && it.triggerAt == previous && (it in alarms.remove || it.status == "canceled")
            }
            finalRows.filter { !it.explicit && it.status == "scheduled" && it.id !in previousIds }.forEach { auto ->
                if (suppressed || finalRows.any { it.explicit && it.status == "scheduled" && it.triggerAt == auto.triggerAt }) {
                    check(ReminderStore.cancel(db, auto.id))
                }
            }
        }
        ReminderRecoveryStore.recordRestore(db, affected)
        null
    }
    if (refusal != null) return refusal
    val scheduler = ReminderScheduler(context)
    val updates = affected.map { scheduler.reconcileChange(db, it) }
    val results = updates.first().results
    val delayed = updates.any { it.pending }
    val missing = additions.any { it.id !in results }
    val approximate = updates.any { ReminderScheduler.Result.INEXACT in it.results.values }
    val status = when {
        delayed || missing -> "sync_pending"
        changeItem -> "updated"
        alarms.add.isEmpty() -> "canceled"
        else -> "scheduled"
    }
    val message = when {
        delayed -> "修改已保存，系统提醒尚未同步。请在日程页点「重试」，不要重复提交。"
        missing -> "修改已保存，部分提醒随后发生变化，请重新查询。"
        changeItem && alarms.changed -> "事项与提醒已一起更新。"
        changeItem -> "已修改：${after.title}。"
        alarms.add.isEmpty() -> "提醒已取消。"
        else -> "已设置提醒。"
    } + if (!delayed && !missing && approximate) "系统未允许精确闹钟，近似提醒可能延迟。" else ""
    return receipt(status, message).put("item_id", id).apply {
        item?.continuationId?.let { put("continuation_id", it) }
        if (alarms.changed) {
            put("canceled_ids", JSONArray(alarms.remove.map { it.id }))
            put("reminder_ids", JSONArray(additions.map { it.id }))
            if (additions.isNotEmpty() && !delayed && !missing) {
                val inexact = additions.any { results[it.id] == ReminderScheduler.Result.INEXACT }
                put("precision", if (inexact) "inexact" else "exact")
            }
            additions.singleOrNull()?.let {
                put("reminder_id", it.id).put("trigger_at", it.triggerAt).put("recurrence", it.recurrenceRule ?: JSONObject.NULL)
            }
            if (additions.isEmpty()) alarms.remove.singleOrNull()?.let { put("reminder_id", it.id) }
        }
    }
}
