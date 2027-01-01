package com.example.qqaihelper.agent

import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ScheduleReviewTest {
    private val shanghai = ZoneId.of("Asia/Shanghai")

    @Test fun sameLocalDaySharesDateWithoutShorteningTheApprovalSummary() {
        val meeting = ClockChange.between("2026-06-01T23:00:00Z", "2026-06-02T00:00:00Z", shanghai)
        val reminder = ClockChange.between(
            "2026-06-01T22:50:00Z", "2026-06-01T23:50:00Z", shanghai,
            reminder = true, note = "带资料", minutesBefore = 10L,
        )
        val day = LocalDate.of(2026, 6, 2)
        assertEquals(ClockChange(day, LocalTime.of(6, 50), LocalTime.of(7, 50), true, "带资料", 10L), reminder)
        val review = ScheduleReview("确认修改", "答辩会", 42L, listOf(
            ScheduleChange("时间", "2026-06-02 08:00", "2026-06-02 07:00", meeting),
            ScheduleChange("提醒", "2026-06-02 07:50 带资料", "2026-06-02 06:50 带资料", reminder),
        ))
        assertEquals(day, review.sharedDate)
        assertEquals(
            "答辩会  ·  #42\n\n时间　2026-06-02 07:00 → 2026-06-02 08:00" +
                "\n\n提醒　2026-06-02 06:50 带资料 → 2026-06-02 07:50 带资料",
            review.summary,
        )
    }

    @Test fun crossingLocalMidnightOrLosingSubMinutePrecisionPreventsShortening() {
        assertNull(ClockChange.between("2026-06-01T15:59:00Z", "2026-06-01T16:00:00Z", shanghai))
        assertNull(ClockChange.between("2026-06-01T07:00:01Z", "2026-06-01T08:00:00Z", shanghai))
        assertNull(ClockChange.between("2026-06-01T07:00:00Z", "2026-06-01T08:00:00.001Z", shanghai))
    }

    @Test fun repeatedWallTimesAndOffsetChangesRequireFullTimestamps() {
        val newYork = ZoneId.of("America/New_York")
        // Both ends have the same offset, but 01:10 and 01:40 each occur twice.
        assertNull(ClockChange.between("2025-11-02T05:10:00Z", "2025-11-02T05:40:00Z", newYork))
        assertNull(ClockChange.between("2025-11-02T05:30:00Z", "2025-11-02T06:30:00Z", newYork))
        assertNull(ClockChange.between("2025-03-09T06:30:00Z", "2025-03-09T07:30:00Z", newYork))
    }

    @Test fun everyRowMustHaveATrustedClockOnTheSameDate() {
        val monday = ScheduleChange("时间", "15:00", "14:00",
            ClockChange.between("2026-06-01T06:00:00Z", "2026-06-01T07:00:00Z", shanghai))
        val tuesday = ScheduleChange("提醒", "15:00", "14:00",
            ClockChange.between("2026-06-02T06:00:00Z", "2026-06-02T07:00:00Z", shanghai, reminder = true))
        val review = ScheduleReview("确认修改", "答辩会", 42L, listOf(monday, tuesday))
        assertNull(review.sharedDate)
        val title = ScheduleChange("标题", "2026-06-01 15:00")
        assertNull(review.copy(changes = listOf(monday, title)).sharedDate)
        assertNull(review.copy(changes = emptyList()).sharedDate)
    }
}
