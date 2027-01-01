package com.example.qqaihelper.ui

import android.content.Context
import android.os.Looper
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import androidx.appcompat.view.ContextThemeWrapper
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ApplicationProvider
import com.example.qqaihelper.HomeActivity
import com.example.qqaihelper.R
import com.example.qqaihelper.data.ScheduleDbHelper
import com.example.qqaihelper.data.ScheduleTime
import com.google.android.material.button.MaterialButton
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ScheduleLargeFontLayoutTest {
    @Test
    fun narrowScreensLargeTextAndPriorityListsUseASingleColumn() {
        assertEquals(2, ScheduleLargeFontLayout.columns(350, 1f, false))
        assertEquals(2, ScheduleLargeFontLayout.columns(390, 1.14f, false))
        assertEquals(1, ScheduleLargeFontLayout.columns(349, 1f, false))
        assertEquals(1, ScheduleLargeFontLayout.columns(390, 1.15f, false))
        assertEquals(1, ScheduleLargeFontLayout.columns(320, 2f, false))
        assertEquals(1, ScheduleLargeFontLayout.columns(480, 1f, true))
    }

    @Test
    @Config(qualifiers = "en-w320dp-h640dp-mdpi")
    fun narrowScreenWithDoubleTextKeepsFixedFiltersAndScrollableGroupsReachable() {
        val originalScale = RuntimeEnvironment.getFontScale()
        val context = ApplicationProvider.getApplicationContext<Context>()
        HomeActivity.resetGraphForTests()
        context.deleteDatabase(ScheduleDbHelper.DATABASE_NAME)
        try {
            RuntimeEnvironment.setFontScale(2f)
            val graph = HomeActivity.graphFor(context)
            val now = graph.clock.now()
            repeat(5) { graph.events.createManual("Course design and research $it", null, null, now) }
            graph.items.create(todayFixture(0, ScheduleTime.iso(now - TimeUnit.DAYS.toMillis(1))), now)

            Robolectric.buildActivity(HomeActivity::class.java).setup().use { controller ->
                val activity = controller.get()
                activity.supportFragmentManager.executePendingTransactions()
                val root = activity.findViewById<View>(R.id.homeRoot)
                val all = root.findViewById<MaterialButton>(R.id.filterAll)
                val today = root.findViewById<MaterialButton>(R.id.filterToday)
                val scroll = root.findViewById<HorizontalScrollView>(R.id.homeGroupScroll)
                val groups = root.findViewById<LinearLayout>(R.id.homeGroupFilters)
                val list = root.findViewById<RecyclerView>(R.id.scheduleList)
                val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
                while ((groups.childCount < 5 || list.adapter?.itemCount != 1) && System.nanoTime() < deadline) {
                    shadowOf(Looper.getMainLooper()).idle()
                    Thread.sleep(10)
                }
                assertTrue(groups.childCount >= 5)
                assertEquals(1, list.adapter?.itemCount)
                assertEquals(2f, root.resources.configuration.fontScale, 0.01f)
                root.measure(
                    View.MeasureSpec.makeMeasureSpec(320, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(640, View.MeasureSpec.EXACTLY),
                )
                root.layout(0, 0, root.measuredWidth, root.measuredHeight)

                assertSame(groups, scroll.getChildAt(0))
                assertFalse(isDescendant(all, scroll))
                assertFalse(isDescendant(today, scroll))
                val minTarget = root.resources.getDimensionPixelSize(R.dimen.notify_touch_target_min)
                listOf(all, today).forEach {
                    assertTrue(it.isShown && it.isClickable)
                    assertTrue(it.width >= minTarget && it.height >= minTarget)
                }
                assertTrue(all.right <= today.left && today.right <= scroll.left)
                assertTrue("At least one event target must fit", scroll.width >= minTarget)
                assertTrue("Cards remain accessible below the filters", list.isShown && list.height >= minTarget)
                assertTrue(today.isSelected)
                scroll.scrollTo(groups.width, 0)
                assertTrue(scroll.scrollX > 0)
                assertTrue(groups.getChildAt(groups.childCount - 1).right - scroll.scrollX <= scroll.width)
                assertTrue("Scrolling must not select a different filter", today.isSelected)
                assertTrue(all.performClick())
                assertTrue(all.isSelected)
                assertFalse(today.isSelected)
            }
        } finally {
            HomeActivity.resetGraphForTests()
            context.deleteDatabase(ScheduleDbHelper.DATABASE_NAME)
            RuntimeEnvironment.setFontScale(originalScale)
        }
    }

    @Test
    fun taskReminderControlsStayScrollableAndKeepSaveActionAtTheBottom() {
        val context = ContextThemeWrapper(ApplicationProvider.getApplicationContext(), R.style.Theme_QQAIHelper)
        val root = LayoutInflater.from(context).inflate(R.layout.activity_item_edit, null, false)
        val scroll = root.findViewById<ScrollView>(R.id.itemEditScroll)
        val reminder = root.findViewById<View>(R.id.itemEditReminderSection)
        val save = root.findViewById<MaterialButton>(R.id.itemEditSave)
        val delete = root.findViewById<MaterialButton>(R.id.itemEditDelete)
        val close = root.findViewById<MaterialButton>(R.id.itemEditClose)
        root.findViewById<View>(R.id.itemEditForm).visibility = View.VISIBLE
        reminder.visibility = View.VISIBLE
        save.visibility = View.VISIBLE

        assertTrue(isDescendant(reminder, scroll))
        assertFalse(isDescendant(save, scroll))
        assertTrue(isDescendant(delete, scroll))
        assertSame(close.parent, save.parent)
        assertNotSame(save.parent, reminder.parent)

        root.measure(
            View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(2400, View.MeasureSpec.EXACTLY),
        )
        root.layout(0, 0, root.measuredWidth, root.measuredHeight)
        assertTrue("Save action must remain inside the visible editor", save.bottom <= root.measuredHeight)
    }

    private fun isDescendant(view: View, ancestor: ViewGroup): Boolean {
        var parent = view.parent
        while (parent is View) {
            if (parent === ancestor) return true
            parent = parent.parent
        }
        return false
    }
}
