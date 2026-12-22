package com.example.qqaihelper.reminder

import java.time.LocalDate
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Test

class ReminderRecurrenceTest {
    private val zone = ZoneId.of("America/New_York")

    @Test fun weeklyReminderAdvancesByLocalWeekdayAcrossDst() {
        val rule = ReminderRecurrence.weeklyRule(LocalDate.parse("2027-03-07"))
        val first = LocalDate.parse("2027-03-07").atTime(9, 30).atZone(zone).toInstant().toEpochMilli()
        val next = ReminderRecurrence.nextAfter(first, rule, "09:30", zone)
        assertEquals("2027-03-14T09:30-04:00[America/New_York]", java.time.Instant.ofEpochMilli(next).atZone(zone).toString())
    }

    @Test fun monthlyReminderSkipsMonthsWithoutTheSelectedDay() {
        val after = LocalDate.parse("2027-01-31").atTime(10, 0).atZone(zone).toInstant().toEpochMilli()
        val next = ReminderRecurrence.nextAfter(after, "FREQ=MONTHLY;BYMONTHDAY=31", "10:00", zone)
        assertEquals(LocalDate.parse("2027-03-31"), java.time.Instant.ofEpochMilli(next).atZone(zone).toLocalDate())
    }

    @Test fun invalidRulesAreRejectedAndWeeklyDaysAreCanonicalized() {
        assertEquals("FREQ=WEEKLY;BYDAY=MO,FR", ReminderRecurrence.normalize("FREQ=WEEKLY;BYDAY=FR,MO"))
        org.junit.Assert.assertThrows(IllegalArgumentException::class.java) {
            ReminderRecurrence.normalize("FREQ=MONTHLY;BYMONTHDAY=32")
        }
    }
}
