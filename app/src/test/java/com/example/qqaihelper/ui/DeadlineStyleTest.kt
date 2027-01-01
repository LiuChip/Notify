package com.example.qqaihelper.ui

import android.content.Context
import android.content.res.Configuration
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import androidx.test.core.app.ApplicationProvider
import com.example.qqaihelper.R
import com.example.qqaihelper.data.ItemType
import com.google.android.material.card.MaterialCardView
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class DeadlineStyleTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val clock = Clock.fixed(Instant.parse("2026-03-08T04:58:00Z"), ZoneId.of("America/New_York"))

    @Test fun calendarBoundariesAcrossSpringForwardHaveDistinctSteps() {
        val styles = listOf(
            DeadlineStyle.OVERDUE, DeadlineStyle.TODAY, DeadlineStyle.TOMORROW, DeadlineStyle.TWO,
            DeadlineStyle.THREE, DeadlineStyle.FOUR, DeadlineStyle.FIVE, DeadlineStyle.SIX,
            DeadlineStyle.NEUTRAL, DeadlineStyle.NEUTRAL,
        )
        styles.forEachIndexed { index, expected ->
            val due = clock.instant().atZone(clock.zone).toLocalDate().plusDays(index - 1L)
                .atStartOfDay(clock.zone).toInstant()
            assertEquals(expected, DeadlineStyle.forItem(todayFixture(1, due.toString()), clock))
        }
    }

    @Test fun onlyOpenTasksUseEffectiveOccurrenceNeverCompatibilityAnchor() {
        val row = todayFixture(1, "2026-03-08T04:59:00Z")
        assertEquals(DeadlineStyle.TODAY, DeadlineStyle.forItem(row, clock))
        assertEquals(DeadlineStyle.TOMORROW, DeadlineStyle.forItem(
            row.copy(nextOccurrence = "2026-03-08T05:01:00Z"), clock,
        ))
        listOf(
            row.copy(type = ItemType.MEMO), row.copy(type = ItemType.SCHEDULE), row.copy(done = true),
            row.copy(dueAt = null), row.copy(dueAt = "invalid"),
        ).forEach { assertEquals(DeadlineStyle.NEUTRAL, DeadlineStyle.forItem(it, clock)) }
    }

    @Test fun deadlineAndThemeTextMeetsContrastInBothModes() {
        for (mode in listOf(Configuration.UI_MODE_NIGHT_YES, Configuration.UI_MODE_NIGHT_NO)) {
            val config = Configuration(context.resources.configuration).apply {
                uiMode = (uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or mode
            }
            val configured = context.createConfigurationContext(config)
            fun verify(ink: Int, bg: Int) {
                val ratio = ColorUtils.calculateContrast(configured.getColor(ink), configured.getColor(bg))
                assertTrue("mode $mode, ${configured.resources.getResourceEntryName(bg)} contrast $ratio", ratio >= 4.5)
            }
            for (style in DeadlineStyle.entries) {
                verify(style.foreground, style.background)
                verify(style.supporting, style.background)
            }
            for (ink in listOf(R.color.notify_ink, R.color.notify_muted, R.color.notify_action, R.color.notify_nav)) {
                verify(ink, R.color.notify_canvas)
                verify(ink, R.color.notify_card)
            }
            verify(R.color.notify_action_ink, R.color.notify_action)
        }
    }

    @Test fun recycledOverdueCardResetsItsBackgroundAndTextForSchedules() {
        val themed = ContextThemeWrapper(context, R.style.Theme_QQAIHelper)
        val card = LayoutInflater.from(themed).inflate(R.layout.item_today_entry, null) as MaterialCardView
        val holder = ScheduleItemAdapter.ItemViewHolder(card)
        val row = todayFixture(1, "2000-01-01T00:00:00Z")
        holder.bind(row, { _, _ -> }, null)
        val title = card.findViewById<TextView>(R.id.scheduleItemTitle)
        assertEquals(context.getColor(R.color.notify_overdue), card.cardBackgroundColor.defaultColor)
        assertEquals(context.getColor(R.color.white), title.currentTextColor)
        holder.bind(row.copy(type = ItemType.SCHEDULE), { _, _ -> }, null)
        assertEquals(context.getColor(R.color.notify_card), card.cardBackgroundColor.defaultColor)
        assertEquals(context.getColor(R.color.notify_ink), title.currentTextColor)
    }
}
