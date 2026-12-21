package com.example.qqaihelper.ui

import android.content.Context
import android.view.ViewGroup
import android.widget.Spinner
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.appcompat.app.AlertDialog
import com.example.qqaihelper.HomeActivity
import com.example.qqaihelper.R
import com.example.qqaihelper.data.ScheduleDbHelper
import com.google.android.material.button.MaterialButton
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.robolectric.shadows.ShadowDialog
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ModelUsageActivityTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()

    @Before fun setUp() {
        HomeActivity.resetGraphForTests()
        context.deleteDatabase(ScheduleDbHelper.DATABASE_NAME)
        val usage = HomeActivity.graphFor(context).modelUsage
        val now = System.currentTimeMillis()
        usage.record("model-a", "agent_chat", "cloud", true, now, totalTokens = 21)
        usage.record("model-b", "analysis", "local", false, now)
    }

    @After fun tearDown() {
        HomeActivity.resetGraphForTests()
        context.deleteDatabase(ScheduleDbHelper.DATABASE_NAME)
    }

    @Test fun showsModelPurposeAndTimeFiltersAndAppliesSelectedModel() {
        ActivityScenario.launch(ModelUsageActivity::class.java).use { scenario ->
            awaitRows(scenario, 2)
            scenario.onActivity { activity ->
                assertEquals(4, activity.findViewById<Spinner>(R.id.modelUsagePeriod).adapter.count)
                assertEquals(3, activity.findViewById<Spinner>(R.id.modelUsageModel).adapter.count)
                assertEquals(3, activity.findViewById<Spinner>(R.id.modelUsagePurpose).adapter.count)
                assertTrue(activity.findViewById<ViewGroup>(R.id.modelUsageRows).allText().contains("model-a"))
                val text = activity.findViewById<ViewGroup>(R.id.modelUsageRows).allText()
                assertTrue(text.contains(context.getString(R.string.model_usage_provider_cloud)))
                assertTrue(text.contains(context.getString(R.string.model_usage_provider_local)))
                assertTrue(text.contains(context.getString(R.string.model_usage_tokens_unknown)))
                activity.findViewById<Spinner>(R.id.modelUsageModel).setSelection(1)
            }
            awaitRows(scenario, 1)
            scenario.onActivity { activity ->
                val text = activity.findViewById<ViewGroup>(R.id.modelUsageRows).allText()
                assertTrue(text.contains("model-a"))
                assertTrue(text.contains("21"))
            }
        }
    }

    @Test fun clearConfirmationRemovesAllProvidersAndEveryFilterOption() {
        ActivityScenario.launch(ModelUsageActivity::class.java).use { scenario ->
            awaitRows(scenario, 2)
            scenario.onActivity { activity ->
                activity.findViewById<MaterialButton>(R.id.modelUsageClear).performClick()
                val dialog = ShadowDialog.getLatestDialog() as AlertDialog
                assertTrue(dialog.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled)
                dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
            }
            awaitRows(scenario, 1)
            scenario.onActivity { activity ->
                val rows = activity.findViewById<ViewGroup>(R.id.modelUsageRows)
                assertTrue(rows.allText().contains(context.getString(R.string.model_usage_empty)))
                assertEquals(1, activity.findViewById<Spinner>(R.id.modelUsageModel).adapter.count)
                assertEquals(1, activity.findViewById<Spinner>(R.id.modelUsagePurpose).adapter.count)
            }
        }
    }

    private fun awaitRows(scenario: ActivityScenario<ModelUsageActivity>, expected: Int) {
        repeat(100) {
            var count = -1
            scenario.onActivity { count = it.findViewById<ViewGroup>(R.id.modelUsageRows).childCount }
            if (count == expected) return
            Thread.sleep(10)
        }
        var actual = -1
        scenario.onActivity { actual = it.findViewById<ViewGroup>(R.id.modelUsageRows).childCount }
        assertEquals(expected, actual)
    }

    private fun ViewGroup.allText(): String = buildString {
        for (index in 0 until childCount) {
            val child = getChildAt(index)
            when (child) {
                is TextView -> append(child.text).append('\n')
                is ViewGroup -> append(child.allText()).append('\n')
            }
        }
    }
}
