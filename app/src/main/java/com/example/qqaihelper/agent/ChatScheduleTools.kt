package com.example.qqaihelper.agent

import com.example.qqaihelper.data.AllDayWindow
import com.example.qqaihelper.data.Item
import com.example.qqaihelper.data.ScheduleTime
import com.example.qqaihelper.data.allDayLabel
import com.example.qqaihelper.data.inTransaction
import com.example.qqaihelper.reminder.ReminderScheduler
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import org.json.JSONArray
import org.json.JSONObject

internal fun ChatCapabilities.scheduleTools(): List<AgentTool> {
    val zone = ZoneId.systemDefault()
    return listOf(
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
        function("update_schedule", "先查询 item_id。经用户确认后，仅修改指定字段。只改开始日期、钟点或全天活动结束日期时，其余时间字段保持不变。",
            id("item_id"), field("title", required = false), field("content", required = false),
            field("done", required = false, type = "boolean"), field("start_date", "YYYY-MM-DD", false),
            field("start_time", "HH:mm", false), field("end_date", "YYYY-MM-DD，含当天", false)) {
            edit(it, zone, delete = false)
        },
        function("delete_schedule", "先查询 item_id。经用户确认后软删除这一条日程或待办，不能批量删除。", id("item_id")) {
            edit(it, zone, delete = true)
        },
    )
}

private fun date(value: String) = LocalDate.parse(value).also { require(it.year in 1..9998) }
private fun Item.timeLabel(zone: ZoneId) =
    allDayLabel(zone) ?: Instant.parse(nextOccurrence ?: due).atZone(zone).toLocalDateTime().toString()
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
        val previous = Instant.parse(original.due).atZone(zone)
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
        after = after.copy(due = ScheduleTime.iso(due), dueRaw = label, dueInferred = false)
    }
    args.optional("title")?.trim()?.let { title ->
        require(title.length in 1..50 && title.none { it.isISOControl() })
        after = after.copy(title = title)
    }
    args.optional("content")?.let { require(it.length <= 2000); after = after.copy(content = it.ifBlank { null }) }
    if (args.has("done")) after = after.copy(done = args.getBoolean("done"))
    if (!delete && after == original) return receipt("unchanged", "条目没有变化。")
    val updateWindow = !delete && window && (reschedule || after.title != original.title)
    if (updateWindow && (event == null || event.itemCount != 1 || event.endAt != original.due)) {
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
                    start ?: parent.startAt?.let(ScheduleTime::epoch), ScheduleTime.epoch(after.due), now)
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
