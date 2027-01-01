package com.example.qqaihelper.agent

import com.example.qqaihelper.data.AllDayWindow
import com.example.qqaihelper.data.AppGraph
import com.example.qqaihelper.data.EventSummary
import com.example.qqaihelper.data.IcalendarExchange
import com.example.qqaihelper.data.Item
import com.example.qqaihelper.data.ItemType
import com.example.qqaihelper.data.RecurrenceCalculator
import com.example.qqaihelper.data.ScheduleTime
import com.example.qqaihelper.data.allDayLabel
import com.example.qqaihelper.reminder.ReminderStore
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import org.json.JSONObject

/** Computes a reviewable change without touching the database until the caller confirms it. */
internal class ScheduleItemPatch private constructor(
    private val graph: AppGraph,
    private val before: Item,
    val after: Item,
    private val source: EventSummary?,
    private val target: EventSummary?,
    private val parent: Item?,
    private val window: WindowEdit?,
    private val continuation: Item?,
    val changes: List<ScheduleChange>,
) {
    val summary get() = changes.joinToString("\n") { it.describe() }
    /** An imported meeting's visibility deadline can be its end, not its start. */
    fun reminderAnchor(zone: ZoneId): String? = when {
        after.nextOccurrence != null -> after.nextOccurrence
        after.dueAt == null -> null
        window?.start != null -> ScheduleTime.iso(window.start)
        else -> reminderAnchor(after, target, zone)
    }
    val changed: Boolean get() = before != after
    var continuationId: Long? = null
        private set

    private fun hierarchyChanges() = after.type != before.type || after.eventId != before.eventId || continuation != null

    // Include deleted children too. Restoring one cannot leave a dangling relationship
    // to an item that has become a memo, or move it to a different event from its parent.
    private fun hasChildren(): Boolean = graph.helper.readableDatabase.rawQuery(
        "SELECT 1 FROM item WHERE parent_id=? LIMIT 1", arrayOf(before.id.toString()),
    ).use { it.moveToFirst() }

    fun stillCurrent(): Boolean = graph.items.get(before.id) == before &&
        before.eventId?.let(graph.events::getSummary) == source &&
        after.eventId?.let(graph.events::getSummary) == target &&
        before.parentId?.let(graph.items::get) == parent &&
        (!hierarchyChanges() || !hasChildren())

    /** The caller owns the transaction, including reminder cancellation and insertion. */
    fun save(now: Long, reminders: List<ReminderStore.Spec> = emptyList()) {
        check(graph.helper.writableDatabase.inTransaction())
        check(stillCurrent())
        val saved = when {
            window == null -> after
            target == null -> after.copy(
                eventId = graph.events.createManual(window.title, window.start, window.end, now),
            )
            else -> {
                graph.events.updateDetails(target.id, window.title, window.start, window.end, now)
                after
            }
        }
        checkNotNull(graph.items.editAvailable(before.id, now, reminders) { saved })
        continuationId = continuation?.let {
            graph.items.create(it.copy(createdAt = ScheduleTime.iso(now)), now)
        }
    }

    private data class WindowEdit(val title: String, val start: Long?, val end: Long?)

    companion object {
        fun reminderAnchor(item: Item, event: EventSummary?, zone: ZoneId): String? {
            item.nextOccurrence?.let { return it }
            if (item.dueAt == null) return null
            val imported = item.sourceApp == IcalendarExchange.SOURCE && event?.endAt == item.dueAt
            if (imported || item.allDayLabel(zone) != null) return event?.startAt
            return item.dueAt
        }

        fun plan(graph: AppGraph, original: Item, args: JSONObject, zone: ZoneId): ScheduleItemPatch {
            val scope = args.optional("scope")
            require(scope == null || scope == "this" || scope == "future")
            val repeating = original.rrule != null
            if (repeating && scope == null) reject("请先确认只修改本次，还是修改本次及以后的循环。")
            require(scope == null || repeating || scope == "future" && args.has("recurrence"))
            val split = scope == "this"
            require(!split || !args.has("recurrence"))
            val base = if (split) original.singleOccurrence() else original
            val source = original.eventId?.let { graph.events.getSummary(it) ?: reject("原分组不存在。") }
            val type = when (args.optional("type")) {
                null -> original.type
                "task" -> ItemType.TASK
                "schedule" -> ItemType.SCHEDULE
                "memo" -> ItemType.MEMO
                else -> throw IllegalArgumentException()
            }
            val remove = args.optBoolean("remove_from_event")
            require(!remove || !args.has("event_id"))
            val eventId = when {
                remove -> null
                args.has("event_id") -> args.getLong("event_id")
                else -> original.eventId
            }
            val target = if (eventId == original.eventId) source else eventId?.let {
                graph.events.getSummary(it)?.takeIf { row -> row.status == "active" }
                    ?: reject("目标分组不存在或已归档，请重新查询。")
            }
            val title = args.optional("title")?.trim()?.also {
                require(it.length in 1..50 && it.none(Char::isISOControl))
            } ?: original.title
            val content = if (args.has("content")) {
                args.getString("content").also { require(it.length <= 2000) }.ifBlank { null }
            } else original.content
            val edited = base.copy(
                type = type, title = title, content = content, eventId = eventId,
                done = args.optBoolean("done", base.done),
            )
            val dates = ScheduleDates(base, source, args, zone)
            val proposed = dates.applyTo(edited, graph.clock.now())
            val changed = proposed != base
            val after = if (changed) proposed else original
            val window = if (!changed) null else dates.windowEdit(after, target)
            val continuation = if (split && changed) original.continueSeries(graph, zone, after) else null
            if (continuation != null && (target != null && window != null ||
                    source?.startAt != null && source.endAt != null)) {
                reject("循环事项关联了独立的起止时间，无法安全拆分本次。请确认是否调整本次及后续。")
            }
            val parent = original.parentId?.let(graph.items::get)
            val changes = if (!changed) emptyList() else buildList {
                if (split) add(ScheduleChange("修改范围", "仅修改本次" +
                    (continuation?.let { "，从 ${it.time(zone)} 起沿用原循环" } ?: "（最后一次）")))
                else if (repeating) add(ScheduleChange("修改范围", "本次及后续循环"))
                if (base.title != title) add(ScheduleChange("标题", title, base.title))
                if (base.type != type) add(ScheduleChange("类型", type.label(), base.type.label()))
                if (base.content != content) add(ScheduleChange("正文", content ?: "清空", base.content ?: "无"))
                if (base.done != after.done) add(ScheduleChange("状态", if (after.done) "标为已完成" else "恢复为未完成"))
                if (source?.id != target?.id) add(ScheduleChange("分组", target.label(), source.label()))
                if (window != null && target == null) add(ScheduleChange("新建全天事件", window.title))
                if (window != null && target != null && target.title != window.title) {
                    add(ScheduleChange("事件名称", window.title, target.title))
                }
                if (dates.timedSpan && window?.start != null && window.end != null && dates.window == null) {
                    add(ScheduleChange("起止时间",
                        dates.interval(ScheduleTime.iso(window.start), ScheduleTime.iso(window.end)),
                        dates.interval(checkNotNull(source?.startAt), source?.endAt)))
                } else {
                    val newTime = dates.window?.label ?: after.time(zone)
                    if (base.time(zone) != newTime) {
                        val clock = if (dates.window == null && base.allDayLabel(zone) == null && after.allDayLabel(zone) == null)
                            ClockChange.between(base.nextOccurrence ?: base.dueAt, after.nextOccurrence ?: after.dueAt, zone)
                        else null
                        add(ScheduleChange("时间", newTime, base.time(zone), clock))
                    }
                }
                if (base.rrule != after.rrule) add(ScheduleChange("循环",
                    after.rrule?.let(::displayRecurrence) ?: "不重复", base.rrule?.let(::displayRecurrence) ?: "无"))
            }
            val patch = ScheduleItemPatch(graph, original, after, source, target, parent, window, continuation, changes)
            if (patch.hierarchyChanges() && (original.parentId != null || patch.hasChildren())) {
                reject("此事项存在父子任务关联，无法单独更改类型、移动分组或拆分循环。")
            }
            return patch
        }

        private fun Item.singleOccurrence(): Item {
            val occurrence = nextOccurrence ?: reject("无法定位需要修改的这一次循环，请重新查询。")
            return copy(due = occurrence, dueAt = occurrence, dueRaw = null, nextOccurrence = null, rrule = null)
        }

        private fun Item.continueSeries(graph: AppGraph, zone: ZoneId, edited: Item): Item? {
            val current = ScheduleTime.epoch(checkNotNull(nextOccurrence))
            val first = ScheduleTime.epoch(dueAt ?: due)
            val next = RecurrenceCalculator.next(current, first, checkNotNull(rrule), zone) ?: return null
            if (edited.dueAt?.let(ScheduleTime::epoch) == next) reject("本次时间与下次循环重合，请重新选择。")
            if (ReminderStore.list(graph.helper.readableDatabase, id).any {
                    it.explicit && it.status in setOf("scheduled", "paused") && it.recurrenceRule != null
                }) reject("本事项另有循环提醒，请先确认如何处理循环提醒。")
            val stamp = ScheduleTime.iso(next)
            // A split cannot export two VEVENTs with an identical UID.
            return copy(id = 0, due = stamp, dueAt = stamp, nextOccurrence = stamp, dueRaw = null, updatedAt = null,
                sourceSender = if (sourceApp == IcalendarExchange.SOURCE) null else sourceSender)
        }

        private fun EventSummary?.label() = this?.let { "${it.title} (#${it.id})" } ?: "未分组"
        private fun ItemType.label() = when (this) {
            ItemType.SCHEDULE -> "日程"
            ItemType.TASK -> "待办"
            ItemType.MEMO -> "备忘"
        }

        private fun Item.time(zone: ZoneId) = allDayLabel(zone)
            ?: (nextOccurrence ?: dueAt)?.let { Instant.parse(it).atZone(zone).toLocalDateTime().toString().replace('T', ' ') }
            ?: "无截止时间"

        private fun reject(reason: String): Nothing = throw SchedulePatchUnavailable(reason)
    }

    /** All-day ranges have both a canonical label and a dedicated event interval. */
    private class ScheduleDates(val base: Item, val source: EventSummary?, val args: JSONObject, val zone: ZoneId) {
        private val oldStart = base.allDayLabel(zone)?.let { LocalDate.parse(it.take(10)) }
        // An imported timed event stores a start/end interval in its event. The item
        // deadline is the end for a one-off event and the start for a recurring event.
        val timedSpan = base.sourceApp == IcalendarExchange.SOURCE && oldStart == null &&
            source?.startAt != null && (source.startAt == base.dueAt || source.endAt == base.dueAt)
        private val duration = if (timedSpan && source?.endAt != null) {
            ScheduleTime.epoch(source.endAt) - ScheduleTime.epoch(checkNotNull(source.startAt))
        } else null
        private val currentStamp = base.nextOccurrence ?: if (timedSpan) source?.startAt else base.dueAt
        private val current = currentStamp?.let { Instant.parse(it).atZone(zone) }
        private val clear = args.optBoolean("clear_due")
        private val reschedule = listOf("start_date", "end_date", "start_time", "all_day").any(args::has)
        var window: AllDayWindow? = null
            private set

        fun applyTo(edited: Item, now: Long): Item {
            require(!(clear && reschedule))
            if (base.nextOccurrence != null && base.rrule == null && (clear || reschedule || args.has("recurrence"))) {
                reject("缺少原始循环规则，请先核对日程。")
            }
            if (duration != null && base.eventId != edited.eventId) reject("移动分组会丢失导入日程的时长，请保留原分组。")
            val rule = when (val incoming = args.optional("recurrence")) {
                null -> base.rrule
                "NONE" -> null
                else -> validateRule(incoming)
            }
            if (clear) {
                require(edited.type == ItemType.TASK && rule == null)
                return edited.copy(due = edited.createdAt, dueAt = null, dueRaw = null, dueInferred = false,
                    rrule = null, nextOccurrence = null)
            }
            val allDay = args.optBoolean("all_day", oldStart != null || args.has("end_date"))
            if (allDay) {
                require(edited.type == ItemType.SCHEDULE && rule == null && !args.has("start_time"))
                val start = date("start_date") ?: oldStart ?: current?.toLocalDate()
                    ?: reject("请补充全天事件的开始日期。")
                val end = date("end_date") ?: if (oldStart != null && oldStart != current?.toLocalDate()) {
                    requireNotNull(current).toLocalDate()
                } else start
                require(start.atStartOfDay(zone).toLocalDate() == start && end.atStartOfDay(zone).toLocalDate() == end)
                val range = AllDayWindow(start, end)
                window = range
                val due = ScheduleTime.iso(range.endMillis(zone))
                return edited.copy(due = due, dueAt = due, dueRaw = range.label, dueInferred = false,
                    rrule = null, nextOccurrence = null)
            }
            require(!args.has("end_date"))
            if (oldStart != null && !args.has("start_time")) reject("从全天改为定时日程时，请指定钟点。")
            if (rule != null) require(edited.type != ItemType.MEMO)
            if (!reschedule && rule == base.rrule) {
                if (edited.type != base.type && edited.type != ItemType.TASK) require(edited.dueAt != null)
                return edited
            }
            val day = date("start_date") ?: oldStart ?: current?.toLocalDate()
                ?: reject("请补充日期后再设置时间或循环。")
            val time = args.optional("start_time")?.let { require(it.length == 5); LocalTime.parse(it) }
                ?: current?.toLocalTime()
            val millis = if (time == null) {
                require(edited.type == ItemType.TASK && day.atStartOfDay(zone).toLocalDate() == day)
                day.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli() - 1
            } else {
                val wall = day.atTime(time)
                if (current != null && wall == current.toLocalDateTime()) current.toInstant().toEpochMilli()
                else wall.toInstant(requireNotNull(zone.rules.getValidOffsets(wall).singleOrNull())).toEpochMilli()
            }
            if (ScheduleTime.iso(millis) == currentStamp && rule == base.rrule && oldStart == null) return edited
            val stamp = ScheduleTime.iso(if (rule == null && duration != null) millis + duration else millis)
            val upcoming = rule?.let {
                require(RecurrenceCalculator.next(millis - 1, millis, it, zone) == millis)
                val next = RecurrenceCalculator.next(now - 1, millis, it, zone)
                    ?: reject("循环规则已结束，请核对日期和结束条件。")
                ScheduleTime.iso(next)
            }
            return edited.copy(due = stamp, dueAt = stamp, dueRaw = time?.let { "$day $it" } ?: day.toString(),
                dueInferred = false, nextOccurrence = upcoming, rrule = rule)
        }

        fun windowEdit(after: Item, target: EventSummary?): WindowEdit? {
            val range = window
            if (timedSpan && target != null && target.id == base.eventId && range == null &&
                (after.dueAt != base.dueAt || after.rrule != base.rrule)) {
                if (target.itemCount != 1) reject("导入日程的时间由多条事项共用，无法单独修改。")
                val anchor = after.dueAt?.let(ScheduleTime::epoch)
                val start = if (after.rrule == null && anchor != null) anchor - (duration ?: 0L) else anchor
                return WindowEdit(target.title, start, if (start != null && duration != null) start + duration else null)
            }
            if (range == null && oldStart == null) return null
            if (base.eventId != after.eventId) {
                if (range != null) reject("全天日期范围依赖原事件，不能直接移动到其他分组。")
                return null
            }
            val title = if (target == null || target.title == base.title) after.title else target.title
            val start = range?.startMillis(zone)
            val end = range?.endMillis(zone)
            if (target == null) {
                require(!args.optBoolean("remove_from_event"))
                return WindowEdit(title, start, end)
            }
            if (start?.let(ScheduleTime::iso) == target.startAt && end?.let(ScheduleTime::iso) == target.endAt &&
                title == target.title) return null
            if (target.itemCount != 1 || oldStart != null && target.endAt != base.dueAt ||
                oldStart == null && !timedSpan && (target.startAt != null || target.endAt != null)) {
                reject("事件的时间范围已变更或由多条事项共用，请先检查分组。")
            }
            return WindowEdit(title, start, end)
        }

        fun interval(start: String, end: String?): String {
            fun local(time: String) = Instant.parse(time).atZone(zone).toLocalDateTime().toString().replace('T', ' ')
            return local(start) + if (end == null) "" else " 至 ${local(end)}"
        }

        private fun date(key: String) = args.optional(key)?.let { LocalDate.parse(it).also { value -> require(value.year in 1..9998) } }

        private fun validateRule(rule: String): String {
            require(rule.length in 1..256)
            val keys = mutableSetOf<String>()
            for (part in rule.split(';')) {
                val key = part.substringBefore('=')
                val value = part.substringAfter('=')
                require(keys.add(key))
                when (key) {
                    "INTERVAL" -> require(value.toIntOrNull()?.let { it in 1..365 } == true)
                    "UNTIL" -> require(ScheduleTime.PATTERN.matches(value) && ScheduleTime.iso(ScheduleTime.epoch(value)) == value)
                }
            }
            require("BYDAY" !in keys || "FREQ=WEEKLY" in rule.split(';'))
            return rule
        }
    }
}
