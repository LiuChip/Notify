package com.example.qqaihelper.ui

import androidx.annotation.ColorRes
import com.example.qqaihelper.R
import com.example.qqaihelper.data.Item
import com.example.qqaihelper.data.ItemType
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.format.DateTimeParseException
import java.time.temporal.ChronoUnit

/** A calendar day can contain 23 or 25 hours. Reminders never change the deadline color. */
internal enum class DeadlineStyle(
    @ColorRes val background: Int,
    @ColorRes val foreground: Int = R.color.notify_warm_ink,
    @ColorRes val supporting: Int = foreground,
) {
    NEUTRAL(R.color.notify_card, R.color.notify_ink, R.color.notify_muted),
    SIX(R.color.notify_day6),
    FIVE(R.color.notify_day5),
    FOUR(R.color.notify_day4),
    THREE(R.color.notify_day3),
    TWO(R.color.notify_day2),
    TOMORROW(R.color.notify_day1),
    TODAY(R.color.notify_day0, R.color.white),
    OVERDUE(R.color.notify_overdue, R.color.white);

    companion object {
        fun forItem(item: Item, clock: Clock = Clock.systemDefaultZone()): DeadlineStyle {
            if (item.type != ItemType.TASK || item.done) return NEUTRAL
            val timestamp = item.nextOccurrence ?: item.dueAt ?: return NEUTRAL
            val deadline = try {
                Instant.parse(timestamp).atZone(clock.zone).toLocalDate()
            } catch (_: DateTimeParseException) {
                return NEUTRAL
            }
            return when (ChronoUnit.DAYS.between(LocalDate.now(clock), deadline)) {
                6L -> SIX
                5L -> FIVE
                4L -> FOUR
                3L -> THREE
                2L -> TWO
                1L -> TOMORROW
                0L -> TODAY
                in Long.MIN_VALUE..-1L -> OVERDUE
                else -> NEUTRAL
            }
        }
    }
}
