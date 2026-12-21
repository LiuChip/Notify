package com.example.qqaihelper.ui

import android.view.LayoutInflater
import android.view.ViewGroup
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import androidx.test.core.app.ApplicationProvider
import androidx.appcompat.view.ContextThemeWrapper
import com.example.qqaihelper.R
import com.google.android.material.button.MaterialButton
import org.junit.Assert.assertEquals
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
}
