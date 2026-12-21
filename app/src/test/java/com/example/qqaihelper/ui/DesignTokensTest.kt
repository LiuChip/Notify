package com.example.qqaihelper.ui

import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.test.core.app.ApplicationProvider
import com.example.qqaihelper.R
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.color.MaterialColors
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [26, 35])
class DesignTokensTest {
    private val context by lazy {
        ContextThemeWrapper(
            ApplicationProvider.getApplicationContext(),
            R.style.Theme_QQAIHelper,
        )
    }

    @Test
    fun sharedMaterialCardStyleUsesCentralRadiusAndSurfaceForCoreCards() {
        val expectedRadius = context.resources.getDimension(R.dimen.notify_card_corner_radius)
        val expectedSurface = MaterialColors.getColor(
            context,
            com.google.android.material.R.attr.colorSurfaceContainerLow,
            0,
        )
        val layouts = listOf(R.layout.fragment_settings, R.layout.item_event, R.layout.item_memo)

        layouts.forEach { layout ->
            val root = LayoutInflater.from(context).inflate(layout, null, false)
            val cards = root.descendants().filterIsInstance<MaterialCardView>().toList()

            assertTrue("layout $layout should contain a Material card", cards.isNotEmpty())
            cards.forEach { card ->
                assertEquals(expectedRadius, card.radius, 0.1f)
                assertEquals(0f, card.cardElevation, 0.1f)
                assertEquals(expectedSurface, card.cardBackgroundColor.defaultColor)
            }
        }
    }

    @Test
    fun settingsActionsShareMaterialStyleAndMeetMinimumTouchTarget() {
        val root = LayoutInflater.from(context).inflate(R.layout.fragment_settings, null, false)
        val minimumTarget = context.resources.getDimensionPixelSize(R.dimen.notify_touch_target_min)
        val actions = root.descendants().filterIsInstance<MaterialButton>().toList()

        assertTrue(actions.isNotEmpty())
        actions.forEach { action ->
            assertTrue(
                "${action.text} should preserve a touch target of at least 48dp",
                action.minimumHeight >= minimumTarget,
            )
            assertEquals(
                context.resources.getDimensionPixelSize(R.dimen.notify_space_lg),
                action.iconPadding,
            )
        }
    }

    private fun View.descendants(): Sequence<View> = sequence {
        yield(this@descendants)
        if (this@descendants is ViewGroup) {
            for (index in 0 until this@descendants.childCount) {
                yieldAll(this@descendants.getChildAt(index).descendants())
            }
        }
    }
}
