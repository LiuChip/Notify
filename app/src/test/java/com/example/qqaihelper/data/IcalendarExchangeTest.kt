package com.example.qqaihelper.data

import java.time.ZoneId
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class IcalendarExchangeTest {
    private val zone = ZoneId.of("America/New_York")
    private val codec = IcalendarExchange(zone)

    private fun file(vararg fields: String): String = fields.mapIndexed { index, data ->
        "BEGIN:VEVENT\nUID:row-$index\nSUMMARY:Course $index\n$data\nEND:VEVENT"
    }.joinToString("\n", "BEGIN:VCALENDAR\nVERSION:2.0\n", "\nEND:VCALENDAR\n")

    @Test fun singleUtcAndFloatingCrossMidnightEventsHaveDeterministicTimes() {
        val parsed = codec.preview(file(
            "DTSTART:20270101T013000Z",
            "DTSTART:20270313T230000\nDTEND:20270314T080000",
            "DTSTART;TZID=Asia/Shanghai:20270313T210000"
        ))
        assertEquals("2027-01-01T01:30:00.000Z", parsed[0].startAt)
        assertEquals("2027-03-14T04:00:00.000Z", parsed[1].startAt)
        assertEquals("2027-03-14T12:00:00.000Z", parsed[1].endAt)
        assertEquals("2027-03-13T13:00:00.000Z", parsed[2].startAt)
        assertEquals(parsed, codec.preview(codec.encode(parsed)))
    }

    @Test fun allDayUsesExclusiveDatesInFilesEvenAcrossDstAndDefaultsToOneDay() {
        val parsed = codec.preview(file(
            "DTSTART;VALUE=DATE:20270314",
            "DTSTART;VALUE=DATE:20270313\nDTEND;VALUE=DATE:20270316"
        ))
        assertEquals("2027-03-14T05:00:00.000Z", parsed.first().startAt)
        assertEquals("2027-03-15T03:59:59.999Z", parsed.first().endAt)
        assertEquals("2027-03-16T03:59:59.999Z", parsed.last().endAt)
        val output = codec.encode(parsed)
        assertTrue(output.contains("DTEND;VALUE=DATE:20270316\r\n"))
        assertEquals(parsed, codec.preview(output))
    }

    @Test fun rejectsDstGapAndInvalidDatesAndUsesEarlierInstantForAnOverlap() {
        val parsed = codec.inspect(file(
            "DTSTART;TZID=America/New_York:20270314T023000",
            "DTSTART;TZID=America/New_York:20271107T013000",
            "DTSTART;VALUE=DATE:20270230",
            "DTSTART;TZID=Unknown/Broken:20270320T130000"
        ))
        assertEquals(3, parsed.skipped)
        assertEquals("2027-11-07T05:30:00.000Z", parsed.events.single().startAt)
    }

    @Test fun recurringWeekdaysPreserveLocalTimeAcrossDstAndDailyCountBecomesInclusiveUntil() {
        val parsed = codec.preview(file(
            "DTSTART;TZID=America/New_York:20270312T080000\nRRULE:FREQ=WEEKLY;BYDAY=MO,FR;COUNT=3",
            "DTSTART;TZID=America/New_York:20270313T080000\nRRULE:FREQ=DAILY;COUNT=2"
        ))
        assertEquals("FREQ=WEEKLY;BYDAY=MO,FR;UNTIL=2027-03-19T12:00:00.000Z", parsed[0].recurrence)
        assertEquals("FREQ=DAILY;UNTIL=2027-03-14T12:00:00.000Z", parsed[1].recurrence)
        val output = codec.encode(parsed)
        assertTrue(output.contains("RRULE:FREQ=WEEKLY;BYDAY=MO,FR;UNTIL=20270319T080000"))
        assertEquals(parsed, codec.preview(output))
    }

    @Test fun recurringAllDayEventsAreReportedAsUnsupported() {
        val parsed = codec.inspect(file("DTSTART;VALUE=DATE:20270313\nRRULE:FREQ=DAILY"))
        assertTrue(parsed.events.isEmpty())
        assertEquals(1, parsed.skipped)
    }

    @Test fun unsupportedRulesAndExceptionsAreCountedWithoutChangingTheSeries() {
        val data = file(
            "DTSTART:20270205T080000\nRRULE:FREQ=MONTHLY",
            "DTSTART:20270205T080000\nRRULE:FREQ=DAILY\nEXDATE:20270207T080000",
            "DTSTART:20270205T080000\nRRULE:FREQ=DAILY",
            "DTSTART:20270205T090000\nRECURRENCE-ID:20270205T080000",
            "DTSTART:20270205T080000\nBEGIN:VALARM\nDESCRIPTION:alarm text\nEND:VALARM",
            "DTSTART:20270205T100000\nDESCRIPTION:keep this event"
        ).replace("UID:row-3", "UID:row-2")
        val result = codec.inspect(data)
        assertEquals(5, result.skipped)
        assertEquals("keep this event", result.events.single().description)
    }

    @Test fun foldingCountsUtf8BytesAndUnescapesNewlinesWithoutInjectingProperties() {
        val long = "课程🎓".repeat(30)
        val original = codec.preview(file("DTSTART:20270101T013000Z")).single().copy(
            title = long, description = "a,b;c\\n\r\nSUMMARY:fake"
        )
        val output = codec.encode(listOf(original))
        assertTrue(output.split("\r\n").all { it.toByteArray().size <= 75 })
        val decoded = codec.read(output.byteInputStream()).events.single()
        assertEquals(long, decoded.title)
        assertEquals("a,b;c\\n\nSUMMARY:fake", decoded.description)
        assertEquals(original.uid, decoded.uid)
    }

    @Test fun utcWeeklyDefaultsToStartWeekdayAndInvalidOrExcessInputIsRejected() {
        val utc = IcalendarExchange(ZoneOffset.UTC)
        val parsed = utc.preview(file("DTSTART:20270101T013000Z\nRRULE:FREQ=WEEKLY"))
        assertEquals("FREQ=WEEKLY;BYDAY=FR", parsed.single().recurrence)
        assertEquals(parsed, utc.preview(utc.encode(parsed)))
        assertThrows(IllegalArgumentException::class.java) { codec.preview("BEGIN:VCALENDAR\nBEGIN:VEVENT") }
        assertThrows(IllegalArgumentException::class.java) {
            codec.read(ByteArray(IcalendarExchange.MAX_BYTES + 1).inputStream())
        }
    }
}
