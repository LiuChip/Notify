package com.example.qqaihelper.ui

import android.content.Context
import android.content.res.Configuration
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.view.View
import android.widget.CheckBox
import android.widget.FrameLayout
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.test.core.app.ApplicationProvider
import com.example.qqaihelper.R
import com.google.android.material.card.MaterialCardView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "zh")
class TodayCardsTest {
    private val context by lazy { ApplicationProvider.getApplicationContext<Context>() }
    private val resources get() = context.resources
    private val none = TodayReview(0, 0, 0)
    private val empty = TodayAgenda(emptyList(), emptyList(), emptyList(), none, none)

    @Test fun retryIsOnlyAvailableAfterAnAgendaOrReviewLoadError() {
        val theme = ContextThemeWrapper(context, R.style.Theme_QQAIHelper)
        val view = LayoutInflater.from(theme).inflate(R.layout.fragment_today, null, false)
        val retry = view.findViewById<View>(R.id.todayRetry)
        val summary = view.findViewById<TextView>(R.id.todaySummary)
        var retries = 0
        val header = TodayHeader(view) { retries++ }
        assertTrue(ViewCompat.isAccessibilityHeading(view.findViewById(R.id.todayTitle)))
        assertEquals(View.ACCESSIBILITY_LIVE_REGION_POLITE, summary.accessibilityLiveRegion)
        assertEquals(View.GONE, retry.visibility)
        header.showLoading(failed = true)
        assertEquals(View.VISIBLE, retry.visibility)
        assertEquals(resources.getString(R.string.today_load_failed), summary.text.toString())
        retry.performClick()
        assertEquals(1, retries)
        assertEquals(resources.getString(R.string.today_loading), summary.text.toString())
        assertEquals(View.GONE, retry.visibility)
        header.showAgenda(empty, reviewsAvailable = false)
        assertEquals(View.VISIBLE, retry.visibility)
        header.showAgenda(empty, reviewsAvailable = true)
        assertEquals(View.GONE, retry.visibility)
    }

    @Test fun emptyAgendaStillShowsTomorrowAndBothReviewsWithoutClaimingCompletion() {
        val panels = empty.cards(resources).filterIsInstance<TodayCard.Panel>()
        assertEquals("今天暂无待办或日程", empty.summary(resources))
        assertEquals(listOf("明日预览", "晚间回顾", "每周回顾"), panels.map { resources.getString(it.title) })
        assertEquals("明天暂无安排", panels.first().body)
        assertTrue(panels.all { it.body.isNotEmpty() })
        val failed = empty.cards(resources, reviewsAvailable = false).filterIsInstance<TodayCard.Panel>()
        assertTrue(failed.drop(1).all { it.body == resources.getString(R.string.today_review_error) })
    }

    @Test fun lastTaskCompletionPromotesTomorrowAndRetainsOverdueItems() {
        val today = todayFixture(1)
        val tomorrow = todayFixture(2)
        val overdue = todayFixture(3)
        val pending = empty.copy(today = listOf(today), tomorrow = listOf(tomorrow), earlier = listOf(overdue))
        val complete = pending.copy(today = emptyList(), evening = TodayReview(0, 1, 1))
        fun entries(agenda: TodayAgenda) =
            agenda.cards(resources).filterIsInstance<TodayCard.Entry>().map { it.item }
        assertEquals(listOf(today, overdue), entries(pending))
        assertEquals(listOf(tomorrow, overdue), entries(complete))
        assertEquals("今天已完成，明日安排 1 项", complete.summary(resources))
        assertEquals("今天的安排已全部完成", complete.copy(tomorrow = emptyList()).summary(resources))
    }

    @Test fun largeTypePreviewHasHeadingAndBoundedTextAndRecycledPanelsClearIt() {
        val large = Configuration(resources.configuration).apply { fontScale = 2f }
        val parent = FrameLayout(ContextThemeWrapper(context.createConfigurationContext(large), R.style.Theme_QQAIHelper))
        val upcoming = todayFixture(2).copy(title = "明日整理文件".repeat(90))
        val agenda = empty.copy(today = listOf(todayFixture(1)), tomorrow = listOf(upcoming))
        val adapter = TodayCards({ _, _ -> }, { _, _ -> })
        adapter.submitList(agenda.cards(resources))
        val holder = adapter.onCreateViewHolder(parent, adapter.getItemViewType(1))
        adapter.onBindViewHolder(holder, 1)
        val panel = holder.itemView
        assertTrue(panel is MaterialCardView)
        assertTrue(ViewCompat.isAccessibilityHeading(panel.findViewById(R.id.todayPanelTitle)))
        val preview = panel.findViewById<TextView>(R.id.todayPanelPreview)
        assertTrue(preview.text.contains(upcoming.title))
        assertEquals(2, preview.maxLines)
        assertEquals(View.VISIBLE, preview.visibility)
        adapter.onBindViewHolder(holder, 2)
        assertEquals(View.GONE, preview.visibility)
        assertTrue(preview.text.isEmpty())
    }

    @Test fun focusCardOpensTheCorrectItemAndCompletesItsTask() {
        val parent = FrameLayout(ContextThemeWrapper(context, R.style.Theme_QQAIHelper))
        var opened = 0L
        var completed = 0L
        val adapter = TodayCards({ id, done -> if (done) completed = id }, { id, _ -> opened = id })
        adapter.submitList(empty.copy(today = listOf(todayFixture(42))).cards(resources))
        val holder = adapter.onCreateViewHolder(parent, adapter.getItemViewType(0))
        adapter.onBindViewHolder(holder, 0)
        holder.itemView.performClick()
        holder.itemView.findViewById<CheckBox>(R.id.scheduleItemDone).performClick()
        assertEquals(42L, opened)
        assertEquals(42L, completed)
    }

    @Test @Config(qualifiers = "en")
    fun localizedReviewsShowRealCounts() {
        val completed = TodayReview(2, 4, 3)
        val agenda = empty.copy(evening = completed, week = completed)
        val panels = agenda.cards(resources).filterIsInstance<TodayCard.Panel>()
        assertTrue(agenda.summary(resources).startsWith("Today"))
        assertEquals("Weekly review", resources.getString(panels.last().title))
        assertTrue(panels.last().body.contains("3/4"))
        assertFalse(panels.last().body.contains("0/0"))
    }
}
