package com.example.qqaihelper.ui

import android.widget.Button
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.example.qqaihelper.HomeActivity
import androidx.test.core.app.ApplicationProvider
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.action.ViewActions.click
import androidx.test.espresso.action.ViewActions.scrollTo
import androidx.test.espresso.matcher.ViewMatchers.withText
import com.example.qqaihelper.R
import java.util.UUID
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ProfileSettingsIntegrationTest {
    @org.junit.Before
    @org.junit.After
    fun resetGraph() = HomeActivity.resetGraphForTests()

    @Test
    fun confirmingAndDeletingProposalChangesPromptEligibility() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val graph = HomeActivity.graphFor(context)
        val fact = "Profile UI test ${UUID.randomUUID()}"
        val id = graph.profiles.propose(fact, 0.8, "Test", null, graph.clock.now())
        try {
            assertFalse(graph.profiles.queryTop(30, graph.clock.now()).any { it.id == id })
            ActivityScenario.launch(ProfileActivity::class.java).use {
                awaitView(R.string.profile_confirm).perform(scrollTo(), click())
                awaitCondition { graph.profiles.queryTop(30, graph.clock.now()).any { it.id == id } }
                awaitView(R.string.profile_delete).perform(scrollTo(), click())
                onView(org.hamcrest.Matchers.allOf(withText(R.string.profile_delete),
                    androidx.test.espresso.matcher.ViewMatchers.withId(android.R.id.button1))).perform(click())
                awaitCondition { graph.profiles.listForManagement(graph.clock.now()).none { it.id == id } }
                assertFalse(graph.profiles.queryTop(30, graph.clock.now()).any { it.id == id })
            }
        } finally {
            graph.profiles.delete(id)
        }
    }

    @Test
    fun expiredFactPromptsReviewWithoutInjectingStaleData() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val graph = HomeActivity.graphFor(context)
        val now = graph.clock.now()
        val id = graph.profiles.insert("Expired profile test ${UUID.randomUUID()}", 0.9, "Test", now - 1, now - 2)
        try {
            ActivityScenario.launch(ProfileActivity::class.java).use {
                val review = onView(androidx.test.espresso.matcher.ViewMatchers.withTagValue(
                    org.hamcrest.CoreMatchers.equalTo<Any>("review-expired-profile-$id")
                ))
                awaitCondition {
                    try {
                        review.check(androidx.test.espresso.assertion.ViewAssertions.matches(
                            androidx.test.espresso.matcher.ViewMatchers.isAssignableFrom(Button::class.java)
                        ))
                        true
                    } catch (_: androidx.test.espresso.NoMatchingViewException) {
                        false
                    }
                }
                review.perform(scrollTo(), click())
                onView(withText(R.string.profile_edit)).inRoot(
                    androidx.test.espresso.matcher.RootMatchers.isDialog()
                ).check(androidx.test.espresso.assertion.ViewAssertions.matches(
                    androidx.test.espresso.matcher.ViewMatchers.isDisplayed()
                ))
                assertFalse(graph.profiles.queryTop(30, now).any { it.id == id })
                assertTrue(graph.profiles.listForManagement(now).any { it.id == id && it.confidence == 0.3 })
            }
        } finally {
            graph.profiles.delete(id)
        }
    }

    private fun awaitView(label: Int): androidx.test.espresso.ViewInteraction {
        val view = onView(withText(label))
        awaitCondition {
            try {
                view.check(androidx.test.espresso.assertion.ViewAssertions.matches(
                    androidx.test.espresso.matcher.ViewMatchers.withEffectiveVisibility(
                        androidx.test.espresso.matcher.ViewMatchers.Visibility.VISIBLE
                    )
                ))
                true
            } catch (_: androidx.test.espresso.NoMatchingViewException) {
                false
            }
        }
        return view
    }

    private fun awaitCondition(condition: () -> Boolean) {
        val deadline = android.os.SystemClock.elapsedRealtime() + 5_000
        while (!condition()) {
            assertTrue("Profile update did not finish", android.os.SystemClock.elapsedRealtime() < deadline)
            android.os.SystemClock.sleep(25)
        }
    }

    @Test
    fun profileManagementHasAnEntryInSettings() {
        ActivityScenario.launch(HomeActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                activity.supportFragmentManager.beginTransaction()
                    .replace(android.R.id.content, SettingsFragment())
                    .commitNow()
                val root = activity.supportFragmentManager.findFragmentById(android.R.id.content)?.requireView()
                val entry = root?.findViewWithTag<Button>("profile-settings-entry")
                assertNotNull("Settings must expose a profile management entry", entry)
            }
        }
    }
}
