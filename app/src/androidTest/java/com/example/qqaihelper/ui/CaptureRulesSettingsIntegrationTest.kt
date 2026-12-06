package com.example.qqaihelper.ui

import android.content.Context
import android.os.SystemClock
import android.view.View
import android.widget.Button
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.UiController
import androidx.test.espresso.ViewAction
import androidx.test.espresso.action.ViewActions.click
import androidx.test.espresso.action.ViewActions.closeSoftKeyboard
import androidx.test.espresso.action.ViewActions.replaceText
import androidx.test.espresso.action.ViewActions.scrollTo
import androidx.test.espresso.assertion.ViewAssertions.doesNotExist
import androidx.test.espresso.assertion.ViewAssertions.matches
import androidx.test.espresso.matcher.ViewMatchers.isDisplayed
import androidx.test.espresso.matcher.ViewMatchers.withContentDescription
import androidx.test.espresso.matcher.ViewMatchers.withText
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
    @org.junit.Before
    @org.junit.After
    fun resetGraph() = HomeActivity.resetGraphForTests()

    @Test
    fun togglingDisplayedRulePreservesFiltersSavedAfterTheRowWasRendered() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val rules = HomeActivity.graphFor(context).captureRules
        val packageName = "test.capture.${UUID.randomUUID().toString().replace('-', '_')}"
        val original = CaptureRule(packageName, false, listOf("stale"), KeywordMode.OR, false, null)
        rules.save(original)
        try {
            ActivityScenario.launch(RulesActivity::class.java).use {
                val toggle = onView(withContentDescription("${context.getString(R.string.capture_rule_status_enabled)} $packageName"))
                // Write immediately before the click on the main thread, after the row is rendered.
                val click = click()
                toggle.perform(scrollTo(), object : ViewAction {
                    override fun getConstraints() = click.constraints
                    override fun getDescription() = "save newer filters and toggle the displayed rule"
                    override fun perform(controller: UiController, view: View) {
                        assertTrue(rules.updateFilters(packageName, listOf("newer"), KeywordMode.AND, true, "New prompt"))
                        click.perform(controller, view)
                    }
                })
                val deadline = SystemClock.elapsedRealtime() + 5_000
                while (rules.get(packageName)?.enabled != true) {
                    assertTrue("Capture toggle did not persist", SystemClock.elapsedRealtime() < deadline)
                    SystemClock.sleep(25)
                }
                assertEquals(
                    CaptureRule(packageName, true, listOf("newer"), KeywordMode.AND, true, "New prompt"),
                    rules.get(packageName)
                )
            }
        } finally {
            rules.delete(packageName)
        }
    }

    @Test
    fun settingsEditorPersistsChangesToADisabledRule() {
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
                val editButton = onView(withContentDescription("${context.getString(R.string.capture_rule_edit)} $packageName"))
                onView(withText("preserved-keyword")).check(doesNotExist())
                editButton.perform(scrollTo(), click())
                onView(withText("preserved-keyword"))
                    .check(matches(isDisplayed()))
                    .perform(replaceText("saved-keyword"))
                onView(withText("saved-keyword")).perform(closeSoftKeyboard())
                onView(withText(R.string.dialog_save)).perform(click())

                val stored = requireNotNull(graph.captureRules.get(packageName))
                assertFalse("Editing a disabled rule must not enable capture", stored.enabled)
                assertEquals(listOf("saved-keyword"), stored.keywords)
            }
        } finally {
            graph.captureRules.delete(packageName)
        }
    }
}
