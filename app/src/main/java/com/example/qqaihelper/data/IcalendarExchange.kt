package com.example.qqaihelper.data

import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.format.ResolverStyle
import java.util.Locale

/** VEVENT subset. Dates use inclusive end-of-day in Notify and an exclusive end in ICS. */
class IcalendarExchange(private val zone: ZoneId = ZoneId.systemDefault()) {
    data class Candidate(
        val uid: String,
        val title: String,
        val startAt: String,
        val endAt: String?,
        val allDay: Boolean,
        val recurrence: String? = null,
        val description: String? = null,
    ) {
        val due: String get() = if (recurrence != null && !allDay) startAt else endAt ?: startAt
    }

    data class Preview(val events: List<Candidate>, val skipped: Int)
    private data class Field(val params: Map<String, String>, val text: String)
    private data class Stamp(val millis: Long, val date: Boolean, val zone: ZoneId)

    fun read(input: InputStream): Preview {
        val bytes = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            require(bytes.size() + count <= MAX_BYTES)
            bytes.write(buffer, 0, count)
        }
        return inspect(Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes.toByteArray())).toString())
    }

    fun preview(ics: String): List<Candidate> = inspect(ics).events

    fun inspect(ics: String): Preview {
        require(ics.length <= MAX_BYTES && '\u0000' !in ics)
        val stack = mutableListOf<String>()
        val rows = mutableListOf<Candidate>()
        val fields = mutableMapOf<String, Field>()
        val exceptions = mutableSetOf<String>()
        var invalid = false
        var calendar = false
        var count = 0
        // A folded line begins with exactly one continuation byte (space or tab).
        val lines = ics.removePrefix("\uFEFF").replace("\r\n", "\n").replace('\r', '\n')
            .replace(Regex("\n[ \t]"), "").lineSequence()
        for (line in lines) {
            if (line.isBlank()) continue
            val header = line.substringBefore(':')
            val key = header.substringBefore(';').uppercase(Locale.ROOT)
            val value = line.substringAfter(':', "")
            if (key == "BEGIN") {
                require(stack.size < 8)
                val component = value.uppercase(Locale.ROOT)
                if (stack.isEmpty()) {
                    require(component == "VCALENDAR" && !calendar)
                    calendar = true
                } else if (component == "VEVENT") {
                    require(stack.size == 1 && ++count <= MAX_EVENTS)
                    fields.clear()
                    invalid = false
                } else if (stack.lastOrNull() == "VEVENT") {
                    invalid = true
                }
                stack += component
            } else if (key == "END") {
                require(stack.isNotEmpty() && stack.removeAt(stack.lastIndex).equals(value, ignoreCase = true))
                if (value.equals("VEVENT", true)) {
                    if ("RECURRENCE-ID" in fields) fields["UID"]?.let { exceptions += unescape(it.text) }
                    if (!invalid) runCatching { parse(fields) }.getOrNull()?.let(rows::add)
                }
            } else if (stack.size == 1 && key == "METHOD") {
                require(!value.equals("CANCEL", true))
            } else if (stack.lastOrNull() == "VEVENT" && key in SUPPORTED_FIELDS) {
                val params = header.split(';').drop(1).associate {
                    it.substringBefore('=').uppercase(Locale.ROOT) to it.substringAfter('=').trim('"')
                }
                if (fields.put(key, Field(params, value)) != null) invalid = true
            }
        }
        require(calendar && stack.isEmpty())
        val usable = rows.filterNot { it.uid in exceptions }
        return Preview(usable, count - usable.size)
    }

    private fun parse(fields: Map<String, Field>): Candidate {
        require(fields.keys.none { it in UNSUPPORTED_FIELDS })
        require(!fields["STATUS"]?.text.equals("CANCELLED", true))
        val uid = unescape(fields.getValue("UID").text)
        val title = unescape(fields.getValue("SUMMARY").text).trim()
        require(uid.isNotBlank() && uid.length <= 1024 && uid.none(Char::isISOControl))
        require(title.isNotEmpty() && title.length <= 2048)
        val start = stamp(fields.getValue("DTSTART"))
        val end = fields["DTEND"]?.let { stamp(it) }
        require(end == null || end.date == start.date && end.millis > start.millis)
        val last = if (start.date) {
            (end?.millis ?: local(start.millis).toLocalDate().plusDays(1)
                .atStartOfDay(zone).toInstant().toEpochMilli()) - 1
        } else end?.millis
        val rule = fields["RRULE"]?.let {
            // Notify advances recurrences by device-local time. Never shift a foreign series silently.
            require(!start.date) // The current recurrence store has no recurring all-day window representation.
            require(start.zone.rules == zone.rules)
            normalizeRule(it.text, start.millis)
        }
        return Candidate(uid, title, iso(start.millis), last?.let(::iso), start.date, rule,
            fields["DESCRIPTION"]?.let { unescape(it.text) })
    }

    private fun stamp(field: Field): Stamp {
        val text = field.text
        if (field.params["VALUE"].equals("DATE", true) || text.length == 8 && "VALUE" !in field.params) {
            require("TZID" !in field.params && text.length == 8)
            return Stamp(LocalDate.parse(text, DATE).atStartOfDay(zone).toInstant().toEpochMilli(), true, zone)
        }
        require(field.params["VALUE"].orEmpty().uppercase(Locale.ROOT) in setOf("", "DATE-TIME"))
        val utc = text.endsWith('Z')
        require(!utc || "TZID" !in field.params)
        val location = if (utc) ZoneOffset.UTC else field.params["TZID"]?.let { ZoneId.of(it) } ?: zone
        val wall = LocalDateTime.parse(text.removeSuffix("Z"), TIME)
        // Gaps cannot be represented. For repeated wall-clock times use the earlier offset.
        val offset = location.rules.getValidOffsets(wall).first()
        return Stamp(wall.toInstant(offset).toEpochMilli(), false, location)
    }

    /** The domain recurrence engine understands DAILY/WEEKLY and an inclusive, normalized UTC UNTIL. */
    private fun normalizeRule(raw: String, first: Long): String {
        val parts = mutableMapOf<String, String>()
        for (part in raw.uppercase(Locale.ROOT).split(';')) {
            require('=' in part && parts.put(part.substringBefore('='), part.substringAfter('=')) == null)
        }
        val freq = parts.remove("FREQ")
        require(freq == "DAILY" || freq == "WEEKLY")
        val interval = parts.remove("INTERVAL")?.toInt() ?: 1
        require(interval in 1..365)
        val weekday = local(first).dayOfWeek.name.take(2)
        val base = buildString {
            append("FREQ=$freq")
            if (freq == "WEEKLY") {
                val days = parts.remove("BYDAY") ?: weekday
                require(weekday in days.split(','))
                append(";BYDAY=$days")
            }
            if (interval > 1) append(";INTERVAL=$interval")
        }
        val count = parts.remove("COUNT")?.toInt()
        val until = parts.remove("UNTIL")
        require(parts.isEmpty() && (count == null || until == null))
        require(RecurrenceCalculator.next(first - 1, first, base, zone) == first)
        val limit = when {
            count != null -> {
                require(count in 1..512)
                var last = first
                repeat(count - 1) { last = requireNotNull(RecurrenceCalculator.next(last, first, base, zone)) }
                last
            }
            until != null -> {
                if (ScheduleTime.PATTERN.matches(until)) ScheduleTime.epoch(until) else {
                    val stamp = stamp(Field(emptyMap(), until))
                    require(!stamp.date)
                    stamp.millis
                }
            }
            else -> return base
        }
        require(limit >= first)
        return "$base;UNTIL=${iso(limit)}"
    }

    internal fun fromItem(item: Item, event: Event?): Candidate? {
        if (item.type != ItemType.SCHEDULE || item.dueInferred || item.deletedAt != null || item.mergedInto != null) return null
        val due = item.dueAt ?: return null
        val span = event?.takeIf { it.startAt != null && (it.endAt == due || it.startAt == due) }
        val start = span?.startAt ?: due
        val end = span?.endAt?.takeIf { it > start }
        val allDay = end != null && local(ScheduleTime.epoch(start)).toLocalTime() == java.time.LocalTime.MIDNIGHT &&
            local(ScheduleTime.epoch(end) + 1).toLocalTime() == java.time.LocalTime.MIDNIGHT
        val recurrence = item.rrule?.let { stored ->
            if (allDay) return null
            runCatching { normalizeRule(stored, ScheduleTime.epoch(start)) }.getOrNull() ?: return null
        }
        val uid = item.sourceSender?.takeIf { item.sourceApp == SOURCE && it.isNotBlank() }
            ?: "notify-${item.id}-${ScheduleTime.epoch(item.createdAt)}@local"
        return Candidate(uid, item.title, start, end, allDay, recurrence, item.content)
    }

    fun export(items: List<Item>, events: List<Event>): String {
        val byId = events.associateBy { it.id }
        return encode(items.mapNotNull { fromItem(it, it.eventId?.let(byId::get)) })
    }

    internal fun encode(rows: List<Candidate>, now: Long = System.currentTimeMillis()): String = buildString {
        append("BEGIN:VCALENDAR\r\nVERSION:2.0\r\nPRODID:-//Notify//Calendar//EN\r\n")
        for (row in rows) {
            val floating = row.recurrence != null && zone.normalized() != ZoneOffset.UTC
            fun time(millis: Long): String = when {
                row.allDay -> DATE.format(local(millis).toLocalDate())
                floating -> TIME.format(local(millis))
                else -> utc(millis)
            }
            val suffix = if (row.allDay) ";VALUE=DATE" else ""
            append("BEGIN:VEVENT\r\n")
            line("UID:${escape(row.uid)}")
            line("DTSTAMP:${utc(now)}")
            line("SUMMARY:${escape(row.title)}")
            row.description?.let { line("DESCRIPTION:${escape(it)}") }
            line("DTSTART$suffix:${time(ScheduleTime.epoch(row.startAt))}")
            row.endAt?.let { line("DTEND$suffix:${time(ScheduleTime.epoch(it) + if (row.allDay) 1 else 0)}") }
            row.recurrence?.let { rule ->
                require(!row.allDay && rule.none(Char::isISOControl))
                val normalized = normalizeRule(rule, ScheduleTime.epoch(row.startAt)).split(';').joinToString(";") {
                    if (it.startsWith("UNTIL=")) "UNTIL=${time(ScheduleTime.epoch(it.removePrefix("UNTIL=")))}" else it
                }
                line("RRULE:$normalized")
            }
            append("END:VEVENT\r\n")
        }
        append("END:VCALENDAR\r\n")
    }

    private fun StringBuilder.line(value: String) {
        var bytes = 0
        var offset = 0
        while (offset < value.length) {
            val code = value.codePointAt(offset)
            val size = when {
                code < 128 -> 1
                code < 2048 -> 2
                code < 65536 -> 3
                else -> 4
            }
            if (bytes + size > 75) {
                append("\r\n ")
                bytes = 1
            }
            appendCodePoint(code)
            bytes += size
            offset += Character.charCount(code)
        }
        append("\r\n")
    }

    private fun iso(value: Long) = ScheduleTime.iso(value).also { require(ScheduleTime.PATTERN.matches(it)) }
    private fun local(value: Long) = Instant.ofEpochMilli(value).atZone(zone)
    private fun utc(value: Long) = TIME.format(Instant.ofEpochMilli(value).atZone(ZoneOffset.UTC)) + "Z"
    private fun escape(value: String) = value.replace("\\", "\\\\").replace(";", "\\;").replace(",", "\\,")
        .replace("\r\n", "\n").replace('\r', '\n').replace("\n", "\\n")

    private fun unescape(value: String) = buildString {
        var i = 0
        while (i < value.length) {
            val ch = value[i++]
            if (ch != '\\' || i == value.length) append(ch)
            else when (val next = value[i++]) {
                'N', 'n' -> append('\n')
                ',', ';', '\\' -> append(next)
                else -> append('\\').append(next)
            }
        }
    }

    companion object {
        const val SOURCE = "iCalendar"
        const val MAX_BYTES = 2 * 1024 * 1024
        const val MAX_EVENTS = 500
        private val DATE = DateTimeFormatter.ofPattern("uuuuMMdd", Locale.ROOT).withResolverStyle(ResolverStyle.STRICT)
        private val TIME = DateTimeFormatter.ofPattern("uuuuMMdd'T'HHmmss", Locale.ROOT).withResolverStyle(ResolverStyle.STRICT)
        private val UNSUPPORTED_FIELDS = setOf("RDATE", "EXDATE", "RECURRENCE-ID", "DURATION", "EXRULE")
        private val SUPPORTED_FIELDS = UNSUPPORTED_FIELDS + setOf(
            "DTSTART", "DTEND", "UID", "SUMMARY", "DESCRIPTION", "STATUS", "RRULE"
        )
    }
}
