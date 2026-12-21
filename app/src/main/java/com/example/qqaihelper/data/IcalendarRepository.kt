package com.example.qqaihelper.data

import android.database.sqlite.SQLiteOpenHelper
import com.example.qqaihelper.data.IcalendarExchange.Candidate
import java.io.InputStream
import java.time.Instant
import java.time.ZoneId

/** Keep preview free of writes. At confirmation, repeat the checks under the write lock. */
internal class IcalendarRepository(
    private val helper: SQLiteOpenHelper,
    private val clock: Clock,
    private val zone: ZoneId = ZoneId.systemDefault(),
) {
    private val items = ItemRepository(helper)
    private val events = EventRepository(helper)
    private val codec = IcalendarExchange(zone)

    enum class State { NEW, DUPLICATE, CONFLICT }
    data class Row(val event: Candidate, val state: State)
    data class Preview(val rows: List<Row>, val skipped: Int)
    data class Export(val body: String, val count: Int, val skipped: Int)
    class Changed : IllegalStateException()

    fun preview(input: InputStream): Preview {
        val calendar = codec.read(input)
        return Preview(classify(calendar.events, clock.now()), calendar.skipped)
    }

    fun export(): Export {
        val schedules = items.listVisible(null, false, ItemType.SCHEDULE, null)
        val containers = events.listWithSummary().associateBy { it.id }
        val candidates = schedules.mapNotNull { item ->
            val summary = item.eventId?.let(containers::get)
            val parent = summary?.let {
                Event(it.id, it.title, it.category, it.status, it.startAt, it.endAt, null, item.createdAt, null)
            }
            codec.fromItem(item, parent)
        }
        return Export(codec.encode(candidates, clock.now()), candidates.size, schedules.size - candidates.size)
    }

    fun commit(preview: Preview, selected: Set<Int>): List<Long> {
        require(selected.isNotEmpty())
        require(selected.all { it in preview.rows.indices })
        val chosen = selected.sorted().map { preview.rows[it] }
        require(chosen.none { it.state == State.DUPLICATE })
        return helper.writableDatabase.inTransaction {
            val now = clock.now()
            val fresh = classify(chosen.map { it.event }, now)
            if (fresh.indices.any { i ->
                    fresh[i].state == State.DUPLICATE ||
                        fresh[i].state == State.CONFLICT && chosen[i].state != State.CONFLICT
                }) throw Changed()
            fresh.map { insert(it.event, now) }
        }
    }

    private fun snapshot(): List<Pair<Candidate, Boolean>> {
        val containers = events.listWithSummary().associateBy { it.id }
        return items.listVisible(null, false, ItemType.SCHEDULE, null).mapNotNull { item ->
            val group = item.eventId?.let(containers::get)
            val parent = group?.let {
                Event(it.id, it.title, it.category, it.status, it.startAt, it.endAt, null, item.createdAt, null)
            }
            codec.fromItem(item, parent)?.let { it to (!item.done && group?.status != "archived") }
        }
    }

    private fun classify(incoming: List<Candidate>, now: Long): List<Row> {
        val existing = snapshot()
        val known = existing.mapTo(hashSetOf()) { it.first.uid }
        val signatures = existing.mapTo(hashSetOf()) { it.first.copy(uid = "", description = null) }
        val duplicates = incoming.map { !known.add(it.uid) || !signatures.add(it.copy(uid = "", description = null)) }
        val overlaps = mutableSetOf<Int>()
        val intervals = mutableListOf<Interval>()
        existing.forEach { (item, active) -> if (active) intervals.addAll(intervals(item, -1, now)) }
        incoming.forEachIndexed { index, item ->
            if (!duplicates[index]) intervals.addAll(intervals(item, index, now))
        }
        // Sweep half-open intervals. Touching endpoints are fine. Each candidate is marked once.
        var longest: Interval? = null
        for (current in intervals.sortedBy { it.start }) {
            val previous = longest
            if (previous != null && previous.end > current.start && previous.index != current.index) {
                overlaps += current.index
                overlaps += previous.index
            }
            if (previous == null || previous.end < current.end) longest = current
        }
        return incoming.mapIndexed { i, item ->
            Row(item, when {
                duplicates[i] -> State.DUPLICATE
                i in overlaps -> State.CONFLICT
                else -> State.NEW
            })
        }
    }

    private data class Interval(val start: Long, val end: Long, val index: Int)

    private fun intervals(item: Candidate, index: Int, now: Long) = sequence {
        val start = ScheduleTime.epoch(item.startAt)
        val end = item.endAt?.let(ScheduleTime::epoch)?.plus(if (item.allDay) 1L else 0L)
            ?: (start + ConflictDetector.DEFAULT_DURATION_MS)
        yield(Interval(start, end, index))
        val rule = item.recurrence ?: return@sequence
        val first = ScheduleTime.epoch(item.due)
        var after = maxOf(first, now - (end - start))
        repeat(16) {
            val next = runCatching { RecurrenceCalculator.next(after, first, rule, zone) }.getOrNull()
                ?: return@sequence
            val occurrence = if (item.allDay) {
                Instant.ofEpochMilli(next).atZone(zone).toLocalDate().atStartOfDay(zone).toInstant().toEpochMilli()
            } else next
            yield(Interval(occurrence, if (item.allDay) next + 1 else occurrence + end - start, index))
            after = next
        }
    }

    private fun insert(candidate: Candidate, now: Long): Long {
        val start = ScheduleTime.epoch(candidate.startAt)
        val end = candidate.endAt?.let(ScheduleTime::epoch)
        val eventId = events.createManual(candidate.title, start, end, now)
        val label = if (candidate.allDay) {
            AllDayWindow(
                Instant.ofEpochMilli(start).atZone(zone).toLocalDate(),
                Instant.ofEpochMilli(requireNotNull(end)).atZone(zone).toLocalDate(),
            ).label
        } else null
        val next = candidate.recurrence?.let { rule ->
            RecurrenceCalculator.next(now - 1, ScheduleTime.epoch(candidate.due), rule, zone)
                ?.let(ScheduleTime::iso)
        }
        return items.create(Item(
            id = 0L, eventId = eventId, type = ItemType.SCHEDULE, title = candidate.title,
            due = candidate.due, dueInferred = false, dueRaw = label, nextOccurrence = next,
            rrule = candidate.recurrence, done = false, content = candidate.description,
            sourceItems = null, mergedInto = null, deletedAt = null, sourceApp = IcalendarExchange.SOURCE,
            sourceSender = candidate.uid, importance = null, aiCreated = false, createdAt = ScheduleTime.iso(now),
            updatedAt = null,
        ), now)
    }
}
