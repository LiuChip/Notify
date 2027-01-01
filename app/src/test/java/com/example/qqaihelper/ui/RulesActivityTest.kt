package com.example.qqaihelper.ui

import android.content.Context
import android.os.Looper
import android.view.View
import androidx.appcompat.app.AlertDialog
import androidx.test.core.app.ApplicationProvider
import com.example.qqaihelper.HomeActivity
import com.example.qqaihelper.R
import com.example.qqaihelper.data.CaptureRule
import com.example.qqaihelper.data.KeywordMode
import com.example.qqaihelper.security.AppAccess
import com.example.qqaihelper.security.CapabilityPolicy
import com.google.android.material.switchmaterial.SwitchMaterial
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class RulesActivityTest {
    @Before
    @After
    fun resetGraph() = HomeActivity.resetGraphForTests()

    @Test fun pausingPreservesSourcesAndResumingRequiresConfirmation() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val policy = CapabilityPolicy.android(context)
        val rules = HomeActivity.graphFor(context).captureRules
        val source = CaptureRule("com.example.source", true, listOf("deadline"), KeywordMode.AND, false, null)
        rules.save(source)
        context.getSharedPreferences("app_settings", Context.MODE_PRIVATE)
            .edit().putBoolean("service_enabled", true).apply()

        Robolectric.buildActivity(RulesActivity::class.java).setup().use { controller ->
            val activity = controller.get()
            val toggle = activity.findViewById<SwitchMaterial>(R.id.captureListenEnabled)
            val row = activity.findViewById<View>(R.id.captureListenRow)
            assertTrue(toggle.isChecked)
            row.performClick()
            assertFalse(policy.app(AppAccess.NOTIFICATION_CAPTURE))
            assertEquals(source, rules.get(source.packageName))

            row.performClick()
            assertFalse(toggle.isChecked)
            val cancelled = ShadowDialog.getLatestDialog() as AlertDialog
            cancelled.getButton(AlertDialog.BUTTON_NEGATIVE).performClick()
            shadowOf(Looper.getMainLooper()).idle()
            assertFalse(policy.app(AppAccess.NOTIFICATION_CAPTURE))

            toggle.performClick()
            val approved = ShadowDialog.getLatestDialog() as AlertDialog
            approved.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
            shadowOf(Looper.getMainLooper()).idle()
            assertTrue(policy.app(AppAccess.NOTIFICATION_CAPTURE))
            assertTrue(toggle.isChecked)
            assertEquals(source, rules.get(source.packageName))
        }
    }
}
