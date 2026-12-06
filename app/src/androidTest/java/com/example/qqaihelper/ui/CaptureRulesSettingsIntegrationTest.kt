package com.example.qqaihelper.ui

import android.content.Context
import android.widget.Button
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.example.qqaihelper.HomeActivity
import com.example.qqaihelper.R
import com.example.qqaihelper.data.CaptureRule
import com.example.qqaihelper.data.KeywordMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class CaptureRulesSettingsIntegrationTest {
    @Test
    fun settingsExposesRuleManagementIncludingDisabledRulesForEditing() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val graph = HomeActivity.graphFor(context)
        val packageName = "test.capture.${UUID.randomUUID().toString().replace('-', '_')}"
        graph.captureRules.save(
            CaptureRule(packageName, false, listOf("preserved-keyword"), KeywordMode.AND, false, null)
        )
        try {
            ActivityScenario.launch(HomeActivity::class.java).use { scenario ->
                scenario.onActivity { activity ->
                    activity.supportFragmentManager.beginTransaction()
                        .replace(android.R.id.content, SettingsFragment())
                        .commitNow()
                    val root = activity.supportFragmentManager.findFragmentById(android.R.id.content)?.requireView()
                    val entry = root?.findViewWithTag<Button>("capture-rules-settings-entry")
                    assertNotNull("Settings must expose capture rule management", entry)
                    entry!!.performClick()
                }
                // RuleActivity renders all stored rules, including this disabled package.
                androidx.test.espresso.Espresso.onView(
                    androidx.test.espresso.matcher.ViewMatchers.withContentDescription("${context.getString(R.string.capture_rule_edit)} $packageName")
                ).check(androidx.test.espresso.assertion.ViewAssertions.matches(
                    androidx.test.espresso.matcher.ViewMatchers.isDisplayed()
                ))
                androidx.test.espresso.Espresso.onView(
                    androidx.test.espresso.matcher.ViewMatchers.withText("preserved-keyword")
                ).check(androidx.test.espresso.assertion.ViewAssertions.doesNotExist())
                val editButton = androidx.test.espresso.Espresso.onView(
                    androidx.test.espresso.matcher.ViewMatchers.withContentDescription("${context.getString(R.string.capture_rule_edit)} $packageName")
                )
                editButton.perform(androidx.test.espresso.action.ViewActions.click())
                androidx.test.espresso.Espresso.onView(
                    androidx.test.espresso.matcher.ViewMatchers.withText("preserved-keyword")
                ).check(androidx.test.espresso.assertion.ViewAssertions.matches(
                    androidx.test.espresso.matcher.ViewMatchers.isDisplayed()
                ))
                androidx.test.espresso.Espresso.onView(
                    androidx.test.espresso.matcher.ViewMatchers.withText(R.string.dialog_cancel)
                ).perform(androidx.test.espresso.action.ViewActions.click())
                val stored = graph.captureRules.get(packageName)
                assertNotNull(stored)
                assertFalse("Opening/editing a disabled rule must not enable capture", stored!!.enabled)
                assertEquals(listOf("preserved-keyword"), stored.keywords)
            }
        } finally {
            graph.captureRules.delete(packageName)
        }
    }
}
