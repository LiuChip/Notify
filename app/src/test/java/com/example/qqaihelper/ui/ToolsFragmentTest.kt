package com.example.qqaihelper.ui

import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import com.example.qqaihelper.HomeActivity
import com.example.qqaihelper.R
import com.example.qqaihelper.tools.ToolRepository
import com.google.android.material.bottomnavigation.BottomNavigationView
import java.io.File
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "en")
class ToolsFragmentTest {
    @Test
    fun emptyCatalogShowsAnEmptyState() {
        ActivityScenario.launch(HomeActivity::class.java).use { scenario ->
            scenario.openToolsTab()
            scenario.awaitToolsText("No tools in the catalog yet.")
        }
    }

    @Test
    fun catalogDisplaysPersistedToolMetadataWithoutActions() {
        ActivityScenario.launch(HomeActivity::class.java).use { scenario ->
            lateinit var repository: ToolRepository
            scenario.onActivity { activity ->
                repository = ToolRepository(
                    HomeActivity.graphFor(activity).helper,
                    File(activity.noBackupFilesDir, "catalog-test-tools"),
                )
            }
            val tool = repository.create(
                name = "Fixture document converter",
                extensions = listOf(".DOCX", "odt"),
                description = "Converts documents for preview.\nInternal note.",
                source = "print('fixture source')",
                builtin = false,
            )

            scenario.openToolsTab()
            scenario.awaitToolsText(tool.name)
            scenario.onActivity { activity ->
                val view = activity.toolsView()
                assertEquals(listOf(tool.name, ".docx, .odt", tool.description), visibleText(view))
                assertTrue("Tool catalog has clickable controls", !hasClickAction(view))
            }
            assertEquals(tool, repository.get(tool.id))
        }
    }

    private fun ActivityScenario<HomeActivity>.openToolsTab() = onActivity { activity ->
        activity.findViewById<BottomNavigationView>(R.id.bottomNav).selectedItemId = R.id.tools
        activity.supportFragmentManager.executePendingTransactions()
    }

    private fun ActivityScenario<HomeActivity>.awaitToolsText(expected: String) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        var actual = emptyList<String>()
        do {
            shadowOf(Looper.getMainLooper()).idle()
            onActivity { activity ->
                actual = visibleText(activity.toolsView())
            }
            if (expected in actual) return
            Thread.sleep(10)
        } while (System.nanoTime() < deadline)
        assertTrue("Expected '$expected' in visible Tools text: $actual", expected in actual)
    }

    private fun HomeActivity.toolsView(): View =
        (supportFragmentManager.findFragmentById(R.id.fragmentContainer) as ToolsFragment).requireView()

    private fun hasClickAction(view: View): Boolean = view.isClickable || view.isLongClickable ||
        (view is ViewGroup && (0 until view.childCount).any { hasClickAction(view.getChildAt(it)) })

    private fun visibleText(view: View): List<String> = when {
        view.visibility != View.VISIBLE -> emptyList()
        view is TextView -> listOf(view.text.toString())
        view is ViewGroup -> (0 until view.childCount).flatMap { visibleText(view.getChildAt(it)) }
        else -> emptyList()
    }
}
