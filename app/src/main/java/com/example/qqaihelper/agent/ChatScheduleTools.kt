package com.example.qqaihelper.agent

import com.example.qqaihelper.data.Item
import com.example.qqaihelper.data.ItemType
import com.example.qqaihelper.data.SubtaskRepository
import com.example.qqaihelper.data.allDayLabel
import com.example.qqaihelper.data.inTransaction
import com.example.qqaihelper.reminder.ReminderScheduler
import com.example.qqaihelper.reminder.ReminderNotifier
import com.example.qqaihelper.reminder.ReminderStore
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import org.json.JSONArray
import org.json.JSONObject

internal fun ChatCapabilities.scheduleTools(): List<AgentTool> {
    val zone = ZoneId.systemDefault()
    return listOf(
        function("confirm_schedule_proposal", "只有用户明确接受了建议时才调用。列出准确标题、日期、钟点和结束日以请求逐项确认。不得代替用户选择未说明的时间。", field("title", "建议的准确标题"), field("start_date", "YYYY-MM-DD"), field("start_time", "HH:mm", false), field("end_date", "YYYY-MM-DD，含当天", false)) { args ->
            val title = args.getString("title").trim()
            require(title.length in 1..50 && title.none(Char::isISOControl))
            val scheduleArgs = JSONObject().put("title", title).put("type", "schedule")
            args.optional("start_date")?.let { scheduleArgs.put("start_date", it) }
            args.optional("start_time")?.let { scheduleArgs.put("start_time", it) }
            args.optional("end_date")?.let { scheduleArgs.put("end_date", it) }
            require(scheduleArgs.has("start_date"))
            if (scheduleArgs.has("start_time")) require(!scheduleArgs.has("end_date"))
            else if (!scheduleArgs.has("end_date")) scheduleArgs.put("end_date", scheduleArgs.getString("start_date"))
            val response = approve("create_schedule", "确认创建这条日程？", scheduleArgs.toString(2))
            if (!response) return@function declined()
            CreateScheduleTool(graph.decisionApplier, graph.clock, title, zone).execute(scheduleArgs)
        },
        function("query_schedule", "查询日程与待办（含历史和已完成），按日期区间与关键词过滤，每次最多返回 20 条。",
            field("keyword", required = false), field("start_date", "YYYY-MM-DD", false),
            field("end_date", "YYYY-MM-DD，含当天", false),
            field("group_keyword", "按事件分组名查可移动到的分组和编号，与事项查询分开使用", false)) { args ->
            args.optional("group_keyword")?.let { keyword ->
                require(args.length() == 1 && keyword.isNotBlank())
                val groups = graph.events.listActive().filter { it.title.contains(keyword.trim(), ignoreCase = true) }
                return@function receipt("ok", "查到 ${groups.size} 个可用分组。").put("groups", JSONArray(groups.take(20).map {
                    JSONObject().put("event_id", it.id).put("title", it.title)
                }))
            }
            val from = args.optional("start_date")?.let { date(it).atStartOfDay(zone).toInstant().toEpochMilli() }
            val until = args.optional("end_date")?.let { date(it).plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli() }
            require(from == null || until == null || until > from)
            val matches = graph.items.search(args.optional("keyword").orEmpty(), from, until)
            receipt("ok", "查到 ${matches.size} 条日程与待办。")
                .put("total", matches.size).put("items", JSONArray(matches.take(20).map {
                    JSONObject().put("item_id", it.id).put("title", it.title.take(100)).put("type", it.type.name)
                        .put("time", it.timeLabel(zone)).put("done", it.done)
                        .put("event_id", it.eventId ?: JSONObject.NULL).put("all_day", it.allDayLabel(zone) != null)
                        .put("recurrence", it.rrule ?: JSONObject.NULL)
                }))
        },
        function("query_subtasks", "查询一条待办及其父子关系、所有子任务状态和完成进度。传入父任务或子任务编号；只读，不修改事项。", id("item_id")) { args ->
            val selected = graph.items.get(args.getLong("item_id"))
                ?.takeIf { it.type == ItemType.TASK && it.deletedAt == null && it.mergedInto == null }
                ?: return@function unavailable("没有找到可查询的待办。")
            val parentId = selected.parentId ?: selected.id
            val parent = graph.items.get(parentId) ?: return@function unavailable("父任务不存在。")
            val repository = SubtaskRepository(graph.helper)
            val children = repository.list(parentId)
            val progress = repository.progress(parentId)
            receipt("ok", "父任务含有 ${progress.first} 个子任务，其中 ${progress.second} 个已完成。")
                .put("parent", JSONObject().put("item_id", parent.id).put("title", parent.title)
                    .put("done", parent.done).put("deadline", parent.dueAt ?: JSONObject.NULL))
                .put("total", progress.first).put("completed", progress.second)
                .put("subtasks", JSONArray(children.map { child ->
                    JSONObject().put("item_id", child.id).put("title", child.title).put("done", child.done)
                        .put("sort_order", child.sortOrder).put("deadline", child.dueAt ?: JSONObject.NULL)
                }))
        },
        updateScheduleTool(),
        function("delete_schedule", "先查询 item_id。经用户确认后软删除这一条日程或待办，不能批量删除。", id("item_id")) {
            deleteSchedule(it.getLong("item_id"), zone)
        },
    )
}

internal fun ChatCapabilities.reminderTools(): List<AgentTool> {
    val trigger = field("trigger_at", "带时区的 ISO-8601 时间，如 2027-01-01T09:00:00+08:00")
    val label = field("label", required = false)
    val repeat = field("recurrence", "FREQ=DAILY、FREQ=WEEKLY;BYDAY=MO 或 FREQ=MONTHLY;BYMONTHDAY=15，按设备本地时区。", false)
    return listOf(
        function("list_reminders", "查看某条事项的本地提醒状态和时间。", id("item_id")) { args ->
            val itemId = args.getLong("item_id")
            if (graph.items.get(itemId) == null) return@function unavailable("事项不存在。")
            val rows = ReminderStore.list(graph.helper.readableDatabase, itemId)
            receipt("ok", "找到 ${rows.size} 条提醒。")
                .put("notifications_enabled", ReminderNotifier.canNotify(graph.appContextValue))
                .put("reminders", JSONArray(rows.map {
                    JSONObject().put("id", it.id).put("trigger_at", it.triggerAt).put("status", it.status)
                        .put("explicit", it.explicit).put("label", it.label ?: JSONObject.NULL)
                        .put("recurrence", it.recurrenceRule ?: JSONObject.NULL)
                }))
        },
        function("create_reminder", "经用户确认，为未完成事项新增一个独立提醒。时间必须明确且在未来。提前提醒须根据明确的截止时间计算。可重复调用设置多个提醒。",
            id("item_id"), trigger, label, repeat) { args ->
            updateFromReminderTool(args, "create")
        },
        function("update_reminder", "按编号替换待触发提醒。省略标签或循环时沿用原值，循环传 NONE 改为单次。批量或联合修改请用 update_schedule。",
            id("reminder_id"), trigger, label, repeat) { args ->
            updateFromReminderTool(args, "update")
        },
        function("cancel_reminder", "取消指定提醒，循环提醒的后续各次也会取消。", id("reminder_id")) { args ->
            updateFromReminderTool(args, "cancel")
        },
    )
}

private fun date(value: String) = LocalDate.parse(value).also { require(it.year in 1..9998) }
internal fun Item.timeLabel(zone: ZoneId) = allDayLabel(zone)
    ?: (nextOccurrence ?: dueAt)?.let { Instant.parse(it).atZone(zone).toLocalDateTime().toString() }
    ?: "无截止时间"

private suspend fun ChatCapabilities.deleteSchedule(id: Long, zone: ZoneId): JSONObject {
    val item = graph.items.get(id)?.takeIf { it.deletedAt == null && it.mergedInto == null }
        ?: return unavailable("未找到可操作的条目。")
    val event = item.eventId?.let(graph.events::getSummary)
    val summary = "#$id ${item.title}\n${item.timeLabel(zone)} · ${if (item.done) "已完成" else "未完成"}\n${item.content.orEmpty()}"
    if (!approve("delete_schedule", "删除这条日程？", summary)) return declined()
    val db = graph.helper.writableDatabase
    val saved = db.inTransaction {
        if (graph.items.get(id) != item || item.eventId?.let(graph.events::getSummary) != event) return@inTransaction false
        graph.items.softDelete(id, graph.clock.now())
        true
    }
    if (!saved) return receipt("changed", "确认期间数据已变化，未操作。请重新查询。")
    val warning = try {
        val scheduler = ReminderScheduler(graph.appContextValue)
        scheduler.reconcile(db, id)
        item.eventId?.let(scheduler::reconcileEvent)
        ""
    } catch (_: RuntimeException) { "提醒同步尚未完成。" }
    return receipt("deleted", "已删除：${item.title}。$warning").put("item_id", id)
}
