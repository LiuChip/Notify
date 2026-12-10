package com.example.qqaihelper.ui

import android.content.Context
import android.os.Looper
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.test.core.app.ApplicationProvider
import com.example.qqaihelper.R
import com.example.qqaihelper.tools.ThirdPartyToolPolicy
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog
import org.robolectric.Shadows.shadowOf

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "en")
class ThirdPartyToolsSecuritySettingsTest {
    @Test
    fun settingsTabLinksToSecuritySettings() {
        val controller = Robolectric.buildActivity(com.example.qqaihelper.HomeActivity::class.java).setup()
        try {
            val activity = controller.get()
            activity.findViewById<com.google.android.material.bottomnavigation.BottomNavigationView>(R.id.bottomNav)
                .selectedItemId = R.id.settings
            activity.supportFragmentManager.executePendingTransactions()
            activity.findViewById<android.view.View>(R.id.securitySettingsButton).performClick()

            val started = org.robolectric.Shadows.shadowOf(activity).nextStartedActivity
            assertTrue(started.component?.className == SecuritySettingsActivity::class.java.name)
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test
    fun cancellingFirstEnableWarningLeavesPermissionOff() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val preferences = context.getSharedPreferences("third_party_tool_policy", Context.MODE_PRIVATE)
        preferences.edit().clear().commit()
        val controller = Robolectric.buildActivity(SecuritySettingsActivity::class.java).setup()
        try {
            val activity = controller.get()
            val policy = ThirdPartyToolPolicy(activity)
            val toggle = activity.findViewById<android.widget.Switch>(R.id.thirdPartyToolsEnabled)
            assertFalse(toggle.isChecked)

            toggle.performClick()
            val dialog = ShadowDialog.getLatestDialog() as AlertDialog
            val warning = dialog.findViewById<TextView>(android.R.id.message)!!.text.toString()
            assertTrue("Warning body was: [$warning]", warning.contains("Read and upload"))
            assertTrue(warning.contains("Modify or delete"))
            dialog.getButton(AlertDialog.BUTTON_NEGATIVE).performClick()
            shadowOf(Looper.getMainLooper()).idle()

            assertFalse(policy.isEnabled())
            assertFalse(toggle.isChecked)
            assertTrue(policy.requiresEnableWarning())
        } finally {
            controller.pause().stop().destroy()
            preferences.edit().clear().commit()
        }
    }

    @Test
    fun acceptingWarningPersistsPermissionAndTurningItOffPersists() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val preferences = context.getSharedPreferences("third_party_tool_policy", Context.MODE_PRIVATE)
        preferences.edit().clear().commit()
        val controller = Robolectric.buildActivity(SecuritySettingsActivity::class.java).setup()
        try {
            val activity = controller.get()
            val policy = ThirdPartyToolPolicy(activity)
            val toggle = activity.findViewById<android.widget.Switch>(R.id.thirdPartyToolsEnabled)
            toggle.performClick()
            val dialog = ShadowDialog.getLatestDialog() as AlertDialog
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
            shadowOf(Looper.getMainLooper()).idle()

            assertTrue("Policy stayed disabled after confirmation", policy.isEnabled())
            assertTrue(toggle.isChecked)
            assertFalse(policy.requiresEnableWarning())

            toggle.performClick()
            assertFalse(policy.isEnabled())
            assertFalse(toggle.isChecked)
        } finally {
            controller.pause().stop().destroy()
            preferences.edit().clear().commit()
        }
    }
}
