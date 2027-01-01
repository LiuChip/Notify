package com.example.qqaihelper.ui

import android.content.res.Configuration
import android.graphics.drawable.ColorDrawable
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import com.example.qqaihelper.R
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.color.MaterialColors
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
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
        val layouts = listOf(R.layout.fragment_settings, R.layout.settings_block, R.layout.item_event, R.layout.item_memo)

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
        val row = LayoutInflater.from(context).inflate(R.layout.row_settings_entry, null, false)
        assertTrue(row.minimumHeight >= minimumTarget)
        assertTrue(root.findViewById<View>(R.id.settingsSearch).minimumHeight >= minimumTarget)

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

    @Test
    fun reachableModelSettingsAndLogViewerUseMaterialThemeRoles() {
        val surface = MaterialColors.getColor(context, com.google.android.material.R.attr.colorSurface, 0)
        val container = MaterialColors.getColor(
            context,
            com.google.android.material.R.attr.colorSurfaceContainerLow,
            0,
        )
        val onPrimary = MaterialColors.getColor(context, com.google.android.material.R.attr.colorOnPrimary, 0)
        val onSecondary = MaterialColors.getColor(context, com.google.android.material.R.attr.colorOnSecondary, 0)
        val onSurface = MaterialColors.getColor(context, com.google.android.material.R.attr.colorOnSurface, 0)
        val expectedRadius = context.resources.getDimension(R.dimen.notify_card_corner_radius)

        val modelSettings = LayoutInflater.from(context).inflate(R.layout.activity_ai_options, null, false)
        assertEquals(surface, (modelSettings.background as ColorDrawable).color)
        assertEquals(onPrimary, modelSettings.findViewById<Button>(R.id.btnDownloadModel).currentTextColor)
        assertEquals(onSecondary, modelSettings.findViewById<Button>(R.id.btnAutoScan).currentTextColor)
        assertEquals(onPrimary, modelSettings.findViewById<Button>(R.id.btnSaveAiOptions).currentTextColor)
        val modelCards = modelSettings.descendants().filterIsInstance<MaterialCardView>().toList()
        assertTrue(modelCards.isNotEmpty())
        modelCards.forEach { card ->
            assertEquals(container, card.cardBackgroundColor.defaultColor)
            assertEquals(expectedRadius, card.radius, 0.1f)
            assertEquals(0f, card.cardElevation, 0.1f)
        }

        val logViewer = LayoutInflater.from(context).inflate(R.layout.activity_log_viewer, null, false)
        assertEquals(surface, (logViewer.background as ColorDrawable).color)
        assertEquals(onSecondary, logViewer.findViewById<Button>(R.id.btnShareLog).currentTextColor)
        assertEquals(onSurface, logViewer.findViewById<TextView>(R.id.tvLogContent).currentTextColor)
        val logCards = logViewer.descendants().filterIsInstance<MaterialCardView>().toList()
        assertTrue(logCards.isNotEmpty())
        logCards.forEach { card ->
            assertEquals(container, card.cardBackgroundColor.defaultColor)
            assertEquals(expectedRadius, card.radius, 0.1f)
            assertEquals(0f, card.cardElevation, 0.1f)
        }
    }

    @Test
    fun reachableSettingsScreensFollowNightMaterialColors() {
        val configuration = Configuration(context.resources.configuration).apply {
            uiMode = (uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or Configuration.UI_MODE_NIGHT_YES
        }
        val nightContext = ContextThemeWrapper(
            context.createConfigurationContext(configuration),
            R.style.Theme_QQAIHelper,
        )
        val daySurface = MaterialColors.getColor(context, com.google.android.material.R.attr.colorSurface, 0)
        val nightSurface = MaterialColors.getColor(
            nightContext,
            com.google.android.material.R.attr.colorSurface,
            0,
        )
        assertNotEquals(daySurface, nightSurface)

        val modelSettings = LayoutInflater.from(nightContext).inflate(R.layout.activity_ai_options, null, false)
        assertEquals(nightSurface, (modelSettings.background as ColorDrawable).color)
        val logViewer = LayoutInflater.from(nightContext).inflate(R.layout.activity_log_viewer, null, false)
        assertEquals(nightSurface, (logViewer.background as ColorDrawable).color)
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
