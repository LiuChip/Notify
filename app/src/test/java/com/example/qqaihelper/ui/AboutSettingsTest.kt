package com.example.qqaihelper.ui

import android.content.Intent
import android.view.View
import android.widget.TextView
import com.example.qqaihelper.BuildConfig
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
class AboutSettingsTest {
    @Before fun setup() = HomeActivity.resetGraphForTests()
    @After fun tearDown() = HomeActivity.resetGraphForTests()

    @Test fun aboutShowsThisBuildAndSendsTheRepositoryUrlToTheBrowser() {
        Robolectric.buildActivity(HomeActivity::class.java).setup().use { owner ->
            val home = owner.get()
            home.findViewById<BottomNavigationView>(R.id.bottomNav).selectedItemId = R.id.settings
            home.supportFragmentManager.executePendingTransactions()
            val check = home.findViewById<View>(R.id.checkUpdatesButton)
            val source = home.findViewById<View>(R.id.sourceCodeButton)
            assertEquals(check.parent, source.parent)
            assertEquals(BuildConfig.VERSION_NAME, check.findViewById<TextView>(R.id.settingValue).text.toString())
            assertEquals(home.getString(R.string.about_code), source.findViewById<TextView>(R.id.settingTitle).text.toString())
            source.performClick()
            val intent = shadowOf(home).nextStartedActivity
            assertEquals(Intent.ACTION_VIEW, intent.action)
            assertEquals("https://github.com/LiuChip/Notify", intent.dataString)
            assertTrue(intent.hasCategory(Intent.CATEGORY_BROWSABLE))
        }
    }
}
