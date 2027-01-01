package com.example.qqaihelper.agent

import com.example.qqaihelper.data.AllDayWindow
import com.example.qqaihelper.data.Item
import com.example.qqaihelper.data.ItemType
import com.example.qqaihelper.data.SubtaskRepository
import com.example.qqaihelper.data.ScheduleTime
import com.example.qqaihelper.data.allDayLabel
import com.example.qqaihelper.data.inTransaction
import com.example.qqaihelper.reminder.ReminderScheduler
import com.example.qqaihelper.reminder.ReminderNotifier
import com.example.qqaihelper.reminder.ReminderRecurrence
import com.example.qqaihelper.reminder.ReminderStore
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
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
            field("end_date", "YYYY-MM-DD，含当天", false)) { args ->
            val from = args.optional("start_date")?.let { date(it).atStartOfDay(zone).toInstant().toEpochMilli() }
            val until = args.optional("end_date")?.let { date(it).plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli() }
            require(from == null || until == null || until > from)
            val matches = graph.items.search(args.optional("keyword").orEmpty(), from, until)
            receipt("ok", "查到 ${matches.size} 条日程与待办。")
                .put("total", matches.size).put("items", JSONArray(matches.take(20).map {
                    JSONObject().put("item_id", it.id).put("title", it.title.take(100)).put("type", it.type.name)
                        .put("time", it.timeLabel(zone)).put("done", it.done)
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
        function("update_schedule", "先查询 item_id。经用户确认后仅修改指定字段。只改提醒时先查 list_reminders，传 reminder_at 和对应的 reminder_id，不传日程时间。",
            id("item_id"), field("title", required = false), field("content", required = false),
            field("done", required = false, type = "boolean"), field("start_date", "YYYY-MM-DD", false),
            field("start_time", "HH:mm", false), field("end_date", "YYYY-MM-DD，含当天", false),
            field("reminder_id", "原提醒编号，多条待触发提醒时必填", false, "integer"),
            field("reminder_at", "只替换已有提醒的带时区 ISO-8601 时间，不与其他修改混用", false)) { args ->
            if (args.has("reminder_at")) replaceScheduleReminder(args)
            else {
                require(!args.has("reminder_id"))
                edit(args, zone, delete = false)
            }
        },
        function("delete_schedule", "先查询 item_id。经用户确认后软删除这一条日程或待办，不能批量删除。", id("item_id")) {
            edit(it, zone, delete = true)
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
            scheduleReminder(args, null)
        },
        function("update_reminder", "先查询提醒编号，经用户确认，替换该提醒的时间或将本次提醒延后，保留事项截止时间。省略循环规则时沿用原规则，改为单次提醒传 NONE。",
            id("reminder_id"), trigger, label, repeat) { args ->
            val old = ReminderStore.get(graph.helper.readableDatabase, args.getLong("reminder_id"))
                ?.takeIf { it.status == "scheduled" } ?: return@function unavailable("没有找到尚未触发的提醒。")
            scheduleReminder(args, old)
        },
        function("cancel_reminder", "经用户确认后取消指定提醒，循环提醒的后续各次也会取消。", id("reminder_id")) { args ->
            val db = graph.helper.writableDatabase
            val reminderId = args.getLong("reminder_id")
            val row = ReminderStore.get(db, reminderId)?.takeIf { it.status in setOf("scheduled", "paused") }
                ?: return@function unavailable("没有找到可取消的提醒。")
            val item = graph.items.get(row.itemId) ?: return@function unavailable("事项不存在。")
            val warning = if (row.recurrenceRule == null) "无法直接撤销，需重新设置。" else "所有后续循环也会取消，需重新设置。"
            if (!approve("cancel_reminder", "取消本地提醒？",
                    "${item.title}\n提醒 #$reminderId\n${row.triggerAt}\n$warning")) return@function declined()
            val canceled = db.inTransaction {
                graph.items.get(row.itemId) == item && ReminderStore.get(db, reminderId) == row &&
                    ReminderStore.cancel(db, reminderId)
            }
            if (canceled) ReminderScheduler(graph.appContextValue).reconcile(db, row.itemId)
            receipt(if (canceled) "canceled" else "unchanged", if (canceled) "提醒已取消。" else "提醒状态已变化，未操作。")
                .put("reminder_id", reminderId)
        }
    )
}

private val REMINDER_TIME_FIELDS = setOf("item_id", "reminder_id", "reminder_at")

/** Resolve an item-scoped update to the same approval and replacement path as update_reminder. */
private suspend fun ChatCapabilities.replaceScheduleReminder(args: JSONObject): JSONObject {
    policy.require("update_reminder", RunPhase.CHAT)
    if (args.keys().asSequence().any { it !in REMINDER_TIME_FIELDS }) {
        return receipt("invalid_arguments", "请将提醒时间与日程字段分开修改，本次未执行。")
    }
    val itemId = args.getLong("item_id")
    val candidates = ReminderStore.list(graph.helper.readableDatabase, itemId).filter { it.status == "scheduled" }
    val old = when {
        args.has("reminder_id") -> candidates.singleOrNull { it.id == args.getLong("reminder_id") }
        candidates.size > 1 -> return unavailable("此事项有多条提醒，请先用 list_reminders 查询并让用户指定 reminder_id。")
        else -> candidates.singleOrNull()
    } ?: return unavailable("未找到该事项对应的待触发提醒，请重新查询。")
    return scheduleReminder(args, old, args.getString("reminder_at"))
}

private suspend fun ChatCapabilities.scheduleReminder(
    args: JSONObject,
    old: ReminderStore.Reminder?,
    triggerAt: String = args.getString("trigger_at"),
): JSONObject {
    val db = graph.helper.writableDatabase
    val itemId = old?.itemId ?: args.getLong("item_id")
    val item = graph.items.get(itemId)?.takeIf { ReminderStore.eligible(db, itemId) }
        ?: return unavailable("仅可为未完成且未归档的待办或日程设置提醒。")
    val instant = java.time.OffsetDateTime.parse(triggerAt).toInstant()
    require(instant.toEpochMilli() > graph.clock.now())
    val local = instant.atZone(ZoneId.systemDefault())
    val recurrence = when (val rule = args.optional("recurrence")) {
        null -> old?.recurrenceRule
        "NONE" -> { require(old != null); null }
        else -> ReminderRecurrence.normalize(rule)
    }
    val label = args.optional("label")?.also { require(it.length <= 256) } ?: old?.label
    val spec = ReminderStore.Spec(ScheduleTime.iso(instant.toEpochMilli()), label, recurrence,
        recurrence?.let { local.toLocalTime().toString() })
    if (old != null && old.triggerAt == spec.triggerAt && old.label == label && old.recurrenceRule == recurrence) {
        return receipt("unchanged", "提醒没有变化。").put("reminder_id", old.id)
    }
    val summary = buildString {
        append(item.title)
        if (old != null) {
            val previous = Instant.parse(old.triggerAt).atZone(local.zone)
            append("\n原提醒 #${old.id}：$previous，替换后无法直接撤销。")
            append("\n事项时间不变：${item.timeLabel(local.zone)}")
        }
        append("\n新提醒：$local")
        label?.let { append("\n标签：$it") }
        recurrence?.let { append("\n循环：$it") }
    }
    val toolName = if (old == null) "create_reminder" else "update_reminder"
    if (!approve(toolName, if (old == null) "设置本地提醒？" else "替换本地提醒？", summary)) return declined()
    if (!ReminderNotifier.canNotify(graph.appContextValue)) {
        return receipt("permission_denied", "设备已关闭通知或日程提醒渠道，未修改提醒。请先允许通知。")
    }
    val reminderId = db.inTransaction {
        if (graph.items.get(itemId) != item || !ReminderStore.eligible(db, itemId) ||
            instant.toEpochMilli() <= graph.clock.now() || old != null && ReminderStore.get(db, old.id) != old
        ) return@inTransaction null
        if (old != null && !ReminderStore.cancel(db, old.id)) return@inTransaction null
        ReminderStore.create(db, itemId, spec)
    } ?: return receipt("unchanged", "事项、提醒或时间已变化，未操作。")
    val scheduler = ReminderScheduler(graph.appContextValue)
    val result = try {
        if (old != null) scheduler.cancelReminder(old)
        scheduler.reconcileReminder(db, reminderId)
    } catch (_: RuntimeException) {
        ReminderStore.markFailed(db, reminderId)
        return receipt("failed", if (old != null) "原提醒已取消，新提醒调度失败，请重新设置。" else "系统调度失败，请检查提醒权限。")
            .put("reminder_id", reminderId)
    }
    if (result == ReminderScheduler.Result.NOT_SCHEDULED) {
        return receipt("changed", "提醒已保存，但状态随后发生变化，未安排系统提醒。请重新查询。")
            .put("reminder_id", reminderId)
    }
    val exact = result == ReminderScheduler.Result.EXACT
    return receipt("scheduled", if (exact) "已设置提醒。" else "已设置近似提醒，系统未允许精确闹钟，可能延迟。")
        .put("precision", if (exact) "exact" else "inexact")
        .put("reminder_id", reminderId).put("trigger_at", spec.triggerAt)
        .put("recurrence", recurrence ?: JSONObject.NULL)
}


private fun ChatCapabilities.date(value: String): LocalDate = LocalDate.parse(value).also { require(it.year in 1..9998) }

private fun date(value: String) = LocalDate.parse(value).also { require(it.year in 1..9998) }
private fun Item.timeLabel(zone: ZoneId) = allDayLabel(zone)
    ?: (nextOccurrence ?: dueAt)?.let { Instant.parse(it).atZone(zone).toLocalDateTime().toString() }
    ?: "无截止时间"
private fun Item.preview(zone: ZoneId) = "#$id $title\n${timeLabel(zone)} · ${if (done) "已完成" else "未完成"}\n${content.orEmpty()}"

private suspend fun ChatCapabilities.edit(args: JSONObject, zone: ZoneId, delete: Boolean): JSONObject {
    val id = args.getLong("item_id")
    val original = graph.items.get(id)?.takeIf { it.deletedAt == null && it.mergedInto == null }
        ?: return unavailable("未找到可操作的条目。")
    val event = original.eventId?.let(graph.events::getSummary)
    val window = original.allDayLabel(zone) != null
    var after = original
    var start: Long? = null
    val reschedule = args.has("start_date") || args.has("start_time") || args.has("end_date")
    if (reschedule) {
        if (original.rrule != null || original.nextOccurrence != null) return unavailable("请在日程页编辑重复时间。")
        require(!(args.has("start_time") && args.has("end_date")))
        val previous = original.dueAt?.let { Instant.parse(original.nextOccurrence ?: it).atZone(zone) }
            ?: Instant.ofEpochMilli(graph.clock.now()).atZone(zone)
        val day = args.optional("start_date")?.let(::date)
            ?: original.allDayLabel(zone)?.let { date(it.take(10)) } ?: previous.toLocalDate()
        val due: Long
        val label: String
        if (window) {
            if (args.has("start_time")) return unavailable("请在日程页更改为带钟点的安排。")
            val dates = AllDayWindow(day, args.optional("end_date")?.let(::date) ?: previous.toLocalDate())
            require(day.atStartOfDay(zone).toLocalDate() == day && dates.end.atStartOfDay(zone).toLocalDate() == dates.end)
            start = dates.startMillis(zone)
            due = dates.endMillis(zone)
            label = dates.label
        } else {
            if (args.has("end_date")) return unavailable("请在日程页更改为全天事件。")
            val time = args.optional("start_time")?.let { require(it.length == 5); LocalTime.parse(it) }
                ?: previous.toLocalTime()
            val local = day.atTime(time)
            due = local.toInstant(requireNotNull(zone.rules.getValidOffsets(local).singleOrNull())).toEpochMilli()
            label = "$day $time"
        }
        after = after.copy(due = ScheduleTime.iso(due), dueAt = ScheduleTime.iso(due), dueRaw = label, dueInferred = false)
    }
    args.optional("title")?.trim()?.let { title ->
        require(title.length in 1..50 && title.none { it.isISOControl() })
        after = after.copy(title = title)
    }
    args.optional("content")?.let { require(it.length <= 2000); after = after.copy(content = it.ifBlank { null }) }
    if (args.has("done")) after = after.copy(done = args.getBoolean("done"))
    if (!delete && after == original) return receipt("unchanged", "条目没有变化。")
    val updateWindow = !delete && window && (reschedule || after.title != original.title)
    if (updateWindow && (event == null || event.itemCount != 1 || event.endAt != original.dueAt)) {
        return unavailable("事件分组已改变，请前往日程页编辑。")
    }
    val approved = if (delete) approve("delete_schedule", "删除这条日程？", original.preview(zone))
        else approve("update_schedule", "修改这条日程？", "原内容\n${original.preview(zone)}\n\n改为\n${after.preview(zone)}")
    if (!approved) return declined()
    val now = graph.clock.now()
    val saved = graph.helper.writableDatabase.inTransaction {
        if (graph.items.get(id) != original || original.eventId?.let(graph.events::getSummary) != event) return@inTransaction false
        if (delete) graph.items.softDelete(id, now) else {
            if (updateWindow) {
                val parent = checkNotNull(event)
                graph.events.updateDetails(parent.id, if (parent.title == original.title) after.title else parent.title,
                    start ?: parent.startAt?.let(ScheduleTime::epoch), ScheduleTime.epoch(requireNotNull(after.dueAt)), now)
            }
            graph.items.editAvailable(id, now) { after }
        }
        true
    }
    if (!saved) return receipt("changed", "确认期间数据已变化，未操作。请重新查询。")
    val warning = try {
        val scheduler = ReminderScheduler(graph.appContextValue)
        scheduler.reconcile(id)
        original.eventId?.let(scheduler::reconcileEvent)
        ""
    } catch (_: RuntimeException) { "提醒同步尚未完成。" }
    return receipt(if (delete) "deleted" else "updated", "已${if (delete) "删除" else "修改"}：${after.title}。$warning")
        .put("item_id", id)
}
