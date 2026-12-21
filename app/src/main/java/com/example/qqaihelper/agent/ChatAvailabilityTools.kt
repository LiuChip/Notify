package com.example.qqaihelper.agent

import com.example.qqaihelper.data.ItemType
import com.example.qqaihelper.data.inTransaction
import java.time.Instant
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import org.json.JSONArray
import org.json.JSONObject

internal fun ChatCapabilities.availabilityTools(): List<AgentTool> = listOf(
    function(
        "find_free_slots", "只读查询本地连续空闲时段。请展示建议和覆盖范围，未经用户确认不得创建安排。",
        field("start_date", "YYYY-MM-DD"), field("end_date", "YYYY-MM-DD，含当天，最多 31 个自然日"),
        field("duration_minutes", "15 至 1440 分钟", type = "integer"),
    ) { args ->
        val zone = ZoneId.systemDefault()
        val first = LocalDate.parse(args.getString("start_date"))
        val last = LocalDate.parse(args.getString("end_date"))
        val minutes = args.getLong("duration_minutes")
        require(first.year in 1..9998 && last.year in 1..9998)
        require(ChronoUnit.DAYS.between(first, last) in 0L..30L && minutes in 15L..1440L)
        val start = first.atStartOfDay(zone).toInstant().toEpochMilli()
        val end = last.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
        availabilityResult(start, end, zone, minutes)
    },
    function(
        "check_schedule_conflicts", "只读查询指定时间段与已有日程的冲突。首尾相接不算冲突。不要擅自修改或创建安排。",
        field("start_at", "含 UTC 偏移的 ISO-8601 时间"), field("end_at", "不含结束时刻，含 UTC 偏移的 ISO-8601 时间"),
    ) { args ->
        fun instant(key: String): Long {
            val time = OffsetDateTime.parse(args.getString(key))
            require(time.year in 1..9998)
            return time.toInstant().toEpochMilli()
        }
        val start = instant("start_at")
        val end = instant("end_at")
        require(end - start in 1L..31L * 86_400_000L)
        availabilityResult(start, end, ZoneId.systemDefault(), null)
    },
)

private fun ChatCapabilities.availabilityResult(start: Long, end: Long, zone: ZoneId, minutes: Long?): JSONObject {
    require(start < end)
    val now = graph.clock.now()
    // An occurrence can overlap the query even if neither the original deadline nor the
    // maintenance cursor lies within it. Read only open schedules and use a consistent view.
    val (items, events) = graph.helper.readableDatabase.inTransaction {
        graph.items.listVisible(null, false, ItemType.SCHEDULE, false) to
            graph.events.listWithSummary().associateBy { it.id }
    }
    val snapshot = ScheduleAvailability.snapshot(items, events, zone, start, end, now)
    val warnings = buildList {
        if (start < now) add(if (minutes == null) "查询含已过期时段，历史日程可能已归档。" else "查询含已过期时段，空闲建议仅覆盖当前及未来时间。")
        if (items.none { it.eventId?.let(events::get)?.status != "archived" }) add("没有可用日程数据，无法保证实际空闲。")
        if (snapshot.uncertain > 0) add("${snapshot.uncertain} 个日程的时间或重复规则不完整，可能遗漏冲突。")
        if (snapshot.staleRecurrences > 0) add("${snapshot.staleRecurrences} 个重复日程的下次时间缺失或已过期，按已保存的规则估算。")
    }
    fun local(millis: Long) = Instant.ofEpochMilli(millis).atZone(zone).toOffsetDateTime().toString()
    fun interval(from: Long, until: Long) = JSONObject().put("start", local(from)).put("end", local(until))
    val coverage = "仅依据已保存的未完成、未归档日程。全天按本地自然日计算，无结束时间按 60 分钟估算。待办、备忘和未同步安排未计入，数据可能过期。"
    val result = if (minutes != null) {
        val free = if (now >= end) emptyList() else
            ScheduleAvailability.freeIntervals(snapshot.busy, maxOf(start, now), end, minutes * 60_000L)
        receipt("ok", "找到 ${free.size} 个候选空闲时段。$coverage" + warnings.joinToString(""))
            .put("slots", JSONArray(free.take(32).map { interval(it.startMillis, it.endMillis) }))
            .put("duration_minutes", minutes).put("total", free.size).put("truncated", free.size > 32)
    } else {
        val overlaps = snapshot.busy
        receipt("ok", "查到 ${overlaps.size} 个重叠日程。$coverage" + warnings.joinToString(""))
            .put("has_conflict", when {
                overlaps.isNotEmpty() -> true
                warnings.isNotEmpty() -> JSONObject.NULL
                else -> false
            })
            .put("conflicts", JSONArray(overlaps.take(32).map {
                interval(it.startMillis, it.endMillis).put("item_id", it.itemId ?: JSONObject.NULL)
                    .put("title", it.title ?: JSONObject.NULL)
            }))
            .put("total", overlaps.size).put("truncated", overlaps.size > 32)
    }
    return result.put("timezone", zone.id).put("window", interval(start, end)).put("snapshot_at", local(now))
        .put("default_duration_minutes", 60).put("estimated_duration_count", snapshot.defaultDurationCount)
        .put("schedules_without_reliable_time_excluded", snapshot.uncertain)
        .put("stale_recurring_schedules", snapshot.staleRecurrences)
        .put("coverage", coverage).put("warnings", JSONArray(warnings))
}
