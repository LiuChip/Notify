package com.example.qqaihelper.ui

import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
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
import org.robolectric.shadows.ShadowDialog

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "en")
class ToolsFragmentTest {
    @org.junit.Before
    fun clearCatalog() {
        val context = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
        HomeActivity.graphFor(context).helper.writableDatabase.delete("tool", null, null)
    }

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

    @Test
    fun catalogShowsPerReplacementApprovalAndCanDisableActiveTool() = withReplacement { scenario, repository, candidate ->
        val dialog = scenario.openReview()
        scenario.onActivity { dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick() }
        scenario.awaitToolsText("Replacement approved.")
        scenario.awaitToolsText("Replacement approved · local-device-user")
        scenario.onActivity { activity ->
            val matches = ArrayList<View>()
            activity.toolsView().findViewsWithText(matches, "Disable tool")
            matches.single().performClick()
        }
        scenario.awaitToolsText("Tool disabled.")
        assertEquals(ToolRepository.STATUS_STALE, repository.get(candidate.id)?.status)
    }

    @Test
    fun replacementRequiresExplicitConfirmation() = withReplacement { scenario, repository, candidate ->
        scenario.openReview().let { dialog ->
            assertTrue(visibleText(dialog.window!!.decorView).any { it.contains("# reviewed source") })
            scenario.onActivity { dialog.getButton(AlertDialog.BUTTON_NEGATIVE).performClick() }
        }
        assertEquals(ToolRepository.STATUS_PENDING, repository.get(candidate.id)?.status)
        assertEquals(null, repository.approvalFor(candidate.id))

        val dialog = scenario.openReview()
        scenario.onActivity { dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick() }
        scenario.awaitToolsText("Replacement approved.")
        assertEquals(ToolRepository.STATUS_NORMAL, repository.get(candidate.id)?.status)
        assertEquals("local-device-user", repository.approvalFor(candidate.id)?.approvedBy)
    }

    @Test
    fun changedSourceRequiresNewReview() = withReplacement { scenario, repository, candidate ->
        val dialog = scenario.openReview()
        File(candidate.scriptPath).writeText("# different source")
        scenario.onActivity { dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick() }
        scenario.awaitToolsText("Could not approve this replacement. Review it again.")
        assertEquals(ToolRepository.STATUS_PENDING, repository.get(candidate.id)?.status)
        assertEquals(null, repository.approvalFor(candidate.id))
    }

    private fun withReplacement(body: (ActivityScenario<HomeActivity>, ToolRepository, ToolRepository.Tool) -> Unit) {
        ActivityScenario.launch(HomeActivity::class.java).use { scenario ->
            lateinit var repository: ToolRepository
            scenario.onActivity { activity ->
                repository = ToolRepository(HomeActivity.graphFor(activity).helper, File(activity.noBackupFilesDir, "tools"))
            }
            val predecessor = repository.create("Converter", listOf("txt"), "Old description", "# old source", builtin = true)
            repository.setStatus(predecessor.id, ToolRepository.STATUS_STALE)
            val candidate = repository.createReplacement(predecessor.id, listOf("txt"), "New description", "# reviewed source")
            scenario.openToolsTab()
            body(scenario, repository, candidate)
        }
    }

    private fun ActivityScenario<HomeActivity>.openReview(): AlertDialog {
        awaitToolsText("Review replacement")
        onActivity { activity ->
            val matches = ArrayList<View>()
            activity.toolsView().findViewsWithText(matches, "Review replacement", View.FIND_VIEWS_WITH_TEXT)
            matches.single().performClick()
        }
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        do {
            shadowOf(Looper.getMainLooper()).idle()
            val dialog = ShadowDialog.getLatestDialog() as? AlertDialog
            if (dialog?.isShowing == true) return dialog
            Thread.sleep(10)
        } while (System.nanoTime() < deadline)
        error("Replacement review dialog did not open")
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
