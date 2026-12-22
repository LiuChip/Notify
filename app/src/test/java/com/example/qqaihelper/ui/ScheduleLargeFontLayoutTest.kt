package com.example.qqaihelper.ui

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import androidx.test.core.app.ApplicationProvider
import androidx.appcompat.view.ContextThemeWrapper
import com.example.qqaihelper.R
import com.google.android.material.button.MaterialButton
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ScheduleLargeFontLayoutTest {
    private fun inflateSchedule() = LayoutInflater.from(
        ContextThemeWrapper(ApplicationProvider.getApplicationContext(), R.style.Theme_QQAIHelper)
    ).inflate(R.layout.fragment_schedule, null, false)

    @Test
    fun ordinaryFontScaleKeepsTheCompactActionRows() {
        val root = inflateSchedule()

        ScheduleLargeFontLayout.apply(root, 1.0f)

        assertEquals(LinearLayout.HORIZONTAL, root.findViewById<LinearLayout>(R.id.scheduleHeader).orientation)
        assertEquals(LinearLayout.HORIZONTAL, root.findViewById<LinearLayout>(R.id.scheduleAiActions).orientation)
        listOf(R.id.scheduleOrganize, R.id.scheduleSubtasks, R.id.scheduleUndoAi).forEach { id ->
            val button = root.findViewById<MaterialButton>(id)
            assertTrue(button.isSingleLine)
            assertEquals(ViewGroup.LayoutParams.WRAP_CONTENT, button.layoutParams.width)
        }
    }

    @Test
    fun largeFontScaleStacksTheHeaderAndKeepsActionLabelsOnOneLine() {
        val root = inflateSchedule()

        ScheduleLargeFontLayout.apply(root, 2.0f)

        assertEquals(LinearLayout.VERTICAL, root.findViewById<LinearLayout>(R.id.scheduleHeader).orientation)
        assertEquals(LinearLayout.HORIZONTAL, root.findViewById<LinearLayout>(R.id.scheduleAiActions).orientation)
        assertEquals(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            root.findViewById<LinearLayout>(R.id.scheduleAiActions).layoutParams.width
        )
        assertTrue(!root.findViewById<HorizontalScrollView>(R.id.scheduleAiActionScroll).isHorizontalScrollBarEnabled)
        listOf(R.id.scheduleOrganize, R.id.scheduleSubtasks, R.id.scheduleUndoAi).forEach { id ->
            val button = root.findViewById<MaterialButton>(id)
            val params = button.layoutParams as LinearLayout.LayoutParams
            assertEquals(ViewGroup.LayoutParams.WRAP_CONTENT, params.width)
            assertEquals(ViewGroup.LayoutParams.WRAP_CONTENT, params.height)
            assertEquals(0f, params.weight)
            assertTrue(button.minHeight >= (48 * root.resources.displayMetrics.density).toInt())
            assertTrue(button.isSingleLine)
            assertEquals(1, button.maxLines)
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
