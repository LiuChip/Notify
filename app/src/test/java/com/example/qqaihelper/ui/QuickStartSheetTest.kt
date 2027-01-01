package com.example.qqaihelper.ui

import android.view.View
import android.widget.TextView
import com.example.qqaihelper.HomeActivity
import com.example.qqaihelper.R
import com.google.android.material.bottomnavigation.BottomNavigationView
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class QuickStartSheetTest {
    @Before fun setup() = HomeActivity.resetGraphForTests()
    @After fun tearDown() = HomeActivity.resetGraphForTests()

    /** A Settings redesign must keep the guide's labels and routes in sync. */
    @Test fun settingsActionsMatchTheActualRowsAndScreens() {
        Robolectric.buildActivity(HomeActivity::class.java).setup().use { owner ->
            val home = owner.get()
            val nav = home.findViewById<BottomNavigationView>(R.id.bottomNav)
            nav.selectedItemId = R.id.settings
            home.supportFragmentManager.executePendingTransactions()
            val settings = requireNotNull(home.supportFragmentManager.findFragmentById(R.id.fragmentContainer))
            settings.requireView().findViewById<View>(R.id.quickStartSettingsButton).performClick()
            val guide = settings.childFragmentManager.fragments.filterIsInstance<QuickStartSheet>().single().requireView()

            fun verify(buttonId: Int, link: SettingsLink) {
                val row = settings.requireView().findViewById<View>(link.row)
                val button = guide.findViewById<TextView>(buttonId)
                assertEquals(row.findViewById<TextView>(R.id.settingTitle).text.toString(), button.text.toString())
                row.performClick()
                val destination = requireNotNull(shadowOf(home).nextStartedActivity.component)
                button.performClick()
                val fromGuide = shadowOf(home).nextStartedActivity
                assertEquals(destination, fromGuide.component)
                assertTrue(home.packageManager.resolveActivity(fromGuide, 0) != null)
            }
            guide.findViewById<View>(R.id.guideTaskReminders).performClick()
            verify(R.id.guidePermissionsAction, SettingsLink.PERMISSIONS)
            guide.findViewById<View>(R.id.guideTaskChat).performClick()
            verify(R.id.guideModelsAction, SettingsLink.MODELS)
            guide.findViewById<View>(R.id.guideTaskCapture).performClick()
            verify(R.id.guideRulesAction, SettingsLink.CAPTURE)
            verify(R.id.guideListenerAction, SettingsLink.PERMISSIONS)
            guide.findViewById<View>(R.id.guideTaskTools).performClick()
            guide.findViewById<View>(R.id.guideToolsAction).performClick()
            assertEquals(R.id.tools, nav.selectedItemId)
        }
    }
}
