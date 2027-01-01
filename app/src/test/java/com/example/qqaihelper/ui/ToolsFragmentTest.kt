package com.example.qqaihelper.ui

import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.test.core.app.ActivityScenario
import com.example.qqaihelper.HomeActivity
import com.example.qqaihelper.R
import com.example.qqaihelper.tools.ToolApprovalRepository
import com.example.qqaihelper.tools.ToolRepository
import com.example.qqaihelper.tools.ToolRecovery
import com.example.qqaihelper.ai.LlmClient
import com.google.android.material.bottomnavigation.BottomNavigationView
import com.google.android.material.switchmaterial.SwitchMaterial
import java.io.File
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
    private fun approvePending(repository: ToolRepository, id: Long) {
        ToolApprovalRepository(repository).let { approvals ->
            approvals.approve(approvals.review(id), "test-user", "2026-12-14T10:00:00Z")
        }
    }
    @org.junit.Before
    fun clearCatalog() {
        val context = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
        HomeActivity.resetGraphForTests()
        val graph = HomeActivity.graphFor(context)
        graph.thirdPartyToolPolicy.disable()
        kotlinx.coroutines.runBlocking { graph.ensureColdStart() }
        graph.helper.writableDatabase.delete("tool", null, null)
    }

    @Test
    fun manualHealthCheckReportsUnknownWithoutPackagedPython() {
        val context = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
        val graph = HomeActivity.graphFor(context)
        com.example.qqaihelper.tools.BuiltInDocxHealthSample.install(
            graph.appContextValue.assets, File(graph.appContextValue.noBackupFilesDir, "tools"), graph.toolRepository,
        )
        ActivityScenario.launch(HomeActivity::class.java).use { scenario ->
            scenario.openToolsTab()
            scenario.awaitToolsText("Check built-in tools")
            scenario.onActivity { activity ->
                val matches = ArrayList<View>()
                activity.toolsView().findViewsWithText(matches, "Check built-in tools", View.FIND_VIEWS_WITH_TEXT)
                matches.single().performClick()
            }
            scenario.awaitToolsText("Tool health: 0 healthy, 0 stale, 1 unknown")
        }
    }

    @Test
    fun usersCanDeleteThirdPartyToolsWithoutEnablingAgentExecution() {
        val context = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
        val graph = HomeActivity.graphFor(context)
        val tool = graph.toolRepository.create("Manual delete", listOf("txt"), "test", "print('x')", builtin = false)
        val source = File(tool.scriptPath)
        assertTrue(source.isFile)

        ActivityScenario.launch(HomeActivity::class.java).use { scenario ->
            scenario.openToolsTab()
            val dialog = scenario.openCatalogDialog("Delete tool", "Manual delete")
            assertTrue("Delete confirmation should appear", dialog.isShowing)
            scenario.onActivity { dialog!!.getButton(AlertDialog.BUTTON_POSITIVE).performClick() }
            scenario.awaitToolsText("Manual delete", present = false)
        }
        assertEquals(null, graph.toolRepository.get(tool.id))
        assertFalse(source.exists())
        assertFalse(graph.thirdPartyToolPolicy.isEnabled())
    }

    @Test
    fun emptyCatalogShowsAnEmptyState() {
        ActivityScenario.launch(HomeActivity::class.java).use { scenario ->
            scenario.openToolsTab()
            scenario.awaitToolsText("No tools in the catalog yet.")
        }
    }

    @Test
    fun thirdPartyImportButtonsFollowThePersistedOptIn() {
        ActivityScenario.launch(HomeActivity::class.java).use { scenario ->
            scenario.openToolsTab()
            scenario.awaitToolsText("No tools in the catalog yet.")
            scenario.onActivity { activity ->
                assertFalse(activity.findViewById<View>(R.id.toolsImportFileButton).isEnabled)
                assertFalse(activity.findViewById<View>(R.id.toolsImportUrlButton).isEnabled)
                assertEquals(
                    activity.getString(R.string.tools_import_disabled_notice),
                    activity.findViewById<TextView>(R.id.toolsImportNotice).text.toString(),
                )
                HomeActivity.graphFor(activity).thirdPartyToolPolicy.enableAfterAcknowledgement()
            }

            scenario.recreate()
            scenario.openToolsTab()
            scenario.awaitToolsText("Imports enter pending review; scripts are never run during import.")
            scenario.onActivity { activity ->
                assertTrue(activity.findViewById<View>(R.id.toolsImportFileButton).isEnabled)
                assertTrue(activity.findViewById<View>(R.id.toolsImportUrlButton).isEnabled)
            }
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
                val catalog = activity.findViewById<View>(R.id.toolsCatalogRows)
                assertEquals(listOf(tool.name, ".docx, .odt", "ⓘ", "", tool.description), visibleText(catalog))
                val title = ArrayList<View>()
                catalog.findViewsWithText(title, tool.name, View.FIND_VIEWS_WITH_TEXT)
                assertFalse("Tool metadata itself is inert", title.single().isClickable)
                var card: View = title.single()
                while (card.parent != null && card.parent !== catalog) card = card.parent as View
                assertTrue("Long-pressing a third-party tool opens its delete action", card.isLongClickable)
            }
            assertEquals(tool, repository.get(tool.id))
        }
    }

    @Test
    fun catalogShowsPerReplacementApprovalAndCanDisableActiveTool() = withReplacement { scenario, repository, candidate ->
        val dialog = scenario.openReview()
        scenario.onActivity { dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick() }
        scenario.awaitToolStatus(repository, candidate.id, ToolRepository.STATUS_NORMAL)
        // The DB transaction completes before the refreshed catalog is drawn.
        scenario.awaitToolToggle(candidate.id, checked = true, enabled = true)
        val approval = checkNotNull(repository.approvalFor(candidate.id))
        scenario.onActivity { activity ->
            val root = activity.toolsView()
            val approvalText = activity.getString(R.string.tools_replacement_approved, "local-device-user", approval.approvedAt)
            assertTrue(approvalText in visibleText(root))
            val toggle = root.findViewWithTag<SwitchMaterial>("tool-toggle-${candidate.id}")
            assertTrue(toggle.isChecked)
            assertTrue(toggle.isEnabled)
            toggle.isChecked = false
        }
        scenario.awaitToolStatus(repository, candidate.id, ToolRepository.STATUS_STALE)
        // Approved replacement versions cannot be reactivated through the stale-tool recovery path.
        scenario.awaitToolToggle(candidate.id, checked = false, enabled = false)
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
        // The catalog refresh clears the transient success message and reflects the enabled switch.
        scenario.awaitToolStatus(repository, candidate.id, ToolRepository.STATUS_NORMAL)
        assertEquals(ToolRepository.STATUS_NORMAL, repository.get(candidate.id)?.status)
        assertEquals("local-device-user", repository.approvalFor(candidate.id)?.approvedBy)
    }

    @Test
    fun reviewActionDisappearsWhenPredecessorIsReactivated() = withReplacement { scenario, repository, candidate ->
        scenario.awaitToolsText("Review replacement")
        repository.setStatus(checkNotNull(candidate.predecessorId), ToolRepository.STATUS_NORMAL)

        scenario.recreate()
        scenario.openToolsTab()
        scenario.awaitToolsText(candidate.description)
        scenario.onActivity { activity ->
            assertTrue("Review action shown for an active predecessor", "Review replacement" !in visibleText(activity.toolsView()))
        }
    }

    @Test
    fun reviewActionIsHiddenWhenAnotherReplacementWasAlreadyApproved() = withReplacement { scenario, repository, candidate ->
        val sibling = repository.createReplacement(
            checkNotNull(candidate.predecessorId), listOf("txt"), "Approved sibling", "# approved source",
        )
        repository.approveReplacement(sibling.id, "reviewer", "2026-12-07T12:00:00Z")
        repository.setStatus(sibling.id, ToolRepository.STATUS_STALE)

        scenario.recreate()
        scenario.openToolsTab()
        scenario.awaitToolsText(sibling.description)
        scenario.onActivity { activity ->
            val text = visibleText(activity.toolsView())
            assertTrue(candidate.description in text)
            assertTrue("Review action shown despite an approved sibling", "Review replacement" !in text)
        }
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

    @Test
    fun staleThirdPartyToolShowsRelearnRepairAndDeleteActions() {
        ActivityScenario.launch(HomeActivity::class.java).use { scenario ->
            lateinit var repository: ToolRepository
            scenario.onActivity { activity ->
                val graph = HomeActivity.graphFor(activity)
                graph.thirdPartyToolPolicy.enableAfterAcknowledgement()
                repository = graph.toolRepository
            }
            val stale = repository.create("Stale parser", listOf("txt"), "Read text", "# old", false)
            approvePending(repository, stale.id)
            repository.setStatus(stale.id, ToolRepository.STATUS_STALE)
            scenario.openToolsTab()
            scenario.awaitToolsText("Relearn tool")
            scenario.onActivity { activity ->
                val text = visibleText(activity.toolsView())
                assertTrue("Repair manually" in text)
                assertFalse("Deletion is intentionally a long-press action", "Delete tool" in text)
                val matches = ArrayList<View>()
                activity.toolsView().findViewsWithText(matches, stale.name, View.FIND_VIEWS_WITH_TEXT)
                var card: View = matches.first()
                while (card.parent != null && card.parent !== activity.findViewById<View>(R.id.toolsCatalogRows)) {
                    card = card.parent as View
                }
                assertTrue(card.isLongClickable)
            }
        }
    }

    @Test
    fun newPendingToolCanBeReviewedAndRejectedWithoutDeletingItsSource() {
        ActivityScenario.launch(HomeActivity::class.java).use { scenario ->
            lateinit var repository: ToolRepository
            scenario.onActivity { activity ->
                val graph = HomeActivity.graphFor(activity)
                graph.thirdPartyToolPolicy.enableAfterAcknowledgement()
                repository = graph.toolRepository
            }
            val pending = repository.create("Pending course reader", listOf("course"), "Read course schedules", "# review only", false)
            scenario.openToolsTab()
            scenario.awaitToolsText("Review new tool")
            var dialog = scenario.openCatalogDialog("Review new tool")
            assertTrue(visibleText(dialog.window!!.decorView).any { it.contains("# review only") })
            scenario.onActivity { dialog.getButton(AlertDialog.BUTTON_NEUTRAL).performClick() }
            scenario.awaitToolStatus(repository, pending.id, ToolRepository.STATUS_REJECTED)

            val rejected = requireNotNull(repository.get(pending.id))
            assertEquals(ToolRepository.STATUS_REJECTED, rejected.status)
            assertEquals("# review only", File(rejected.scriptPath).readText())
            assertEquals(0, rejected.useCount)
        }
    }

    @Test
    fun newPendingToolRequiresSourceAcknowledgementBeforeApproval() {
        ActivityScenario.launch(HomeActivity::class.java).use { scenario ->
            lateinit var repository: ToolRepository
            scenario.onActivity { activity ->
                val graph = HomeActivity.graphFor(activity)
                graph.thirdPartyToolPolicy.enableAfterAcknowledgement()
                repository = graph.toolRepository
            }
            val pending = repository.create("Approved course reader", listOf("course"), "Read course schedules", "# reviewed source", false)
            scenario.openToolsTab()
            val dialog = scenario.openCatalogDialog("Review new tool")
            scenario.onActivity {
                assertFalse(dialog.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled)
            }
            scenario.onActivity { activity ->
                dialog.findViewById<android.widget.CheckBox>(R.id.toolPendingReviewAcknowledgement)!!.isChecked = true
                dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
            }
            scenario.awaitToolStatus(repository, pending.id, ToolRepository.STATUS_NORMAL)
            val approved = requireNotNull(repository.get(pending.id))
            assertEquals(ToolRepository.STATUS_NORMAL, approved.status)
            assertTrue(repository.approvalFor(pending.id) != null)
            assertEquals(0, approved.useCount)
        }
    }

    @Test
    fun builtInStaleToolHasNoRecoveryActionsAndOpeningCatalogDoesNotCallModel() {
        ActivityScenario.launch(HomeActivity::class.java).use { scenario ->
            lateinit var repository: ToolRepository
            var modelCalls = 0
            scenario.onActivity { activity ->
                val graph = HomeActivity.graphFor(activity)
                graph.thirdPartyToolPolicy.enableAfterAcknowledgement()
                graph.relearnLlmClientForTests = object : LlmClient {
                    override suspend fun complete(system: String, user: String, timeoutMs: Long): String {
                        modelCalls++
                        error("Opening the catalog must not call the model")
                    }
                }
                repository = graph.toolRepository
            }
            val builtin = repository.create("Debug built-in", listOf("txt"), "Fixture", "# fixture", true)
            repository.setStatus(builtin.id, ToolRepository.STATUS_STALE)
            scenario.openToolsTab()
            scenario.awaitToolsText(builtin.name)
            scenario.onActivity { activity ->
                val text = visibleText(activity.toolsView())
                assertFalse("Relearn tool" in text)
                assertFalse("Repair manually" in text)
                assertFalse("Delete tool" in text)
            }
            assertEquals(0, modelCalls)
        }
    }

    @Test
    fun deleteConfirmationShowsLineageCountAndCancelPreservesTools() {
        ActivityScenario.launch(HomeActivity::class.java).use { scenario ->
            lateinit var repository: ToolRepository
            scenario.onActivity { activity ->
                val graph = HomeActivity.graphFor(activity)
                graph.thirdPartyToolPolicy.enableAfterAcknowledgement()
                repository = graph.toolRepository
            }
            val original = repository.create("Delete chain", listOf("txt"), "Read text", "# original", false)
            approvePending(repository, original.id)
            repository.setStatus(original.id, ToolRepository.STATUS_STALE)
            val candidate = repository.createReplacement(original.id, original.extensions, original.description, "# replacement")
            scenario.openToolsTab()

            var dialog = scenario.openCatalogDialog("Delete tool", "Delete chain")
            val prompt = visibleText(dialog.window!!.decorView)
            assertTrue(prompt.any { it.contains("2 linked versions") })
            assertTrue(prompt.any { it.contains("cannot be undone") })
            scenario.onActivity { dialog.getButton(AlertDialog.BUTTON_NEGATIVE).performClick() }
            assertTrue(repository.get(original.id) != null)
            assertTrue(repository.get(candidate.id) != null)

            dialog = scenario.openCatalogDialog("Delete tool", "Delete chain")
            scenario.onActivity { dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick() }
            scenario.awaitToolsText(original.name, present = false)
            assertEquals(null, repository.get(original.id))
            assertEquals(null, repository.get(candidate.id))
        }
    }

    @Test
    fun relearnCreatesOnlyPendingLinkedReplacement() {
        ActivityScenario.launch(HomeActivity::class.java).use { scenario ->
            lateinit var repository: ToolRepository
            var modelCalls = 0
            scenario.onActivity { activity ->
                val graph = HomeActivity.graphFor(activity)
                graph.thirdPartyToolPolicy.enableAfterAcknowledgement()
                graph.relearnLlmClientForTests = object : LlmClient {
                    override suspend fun complete(system: String, user: String, timeoutMs: Long): String {
                        modelCalls++
                        return """{"name":"Relearned parser","extensions":["txt"],"description":"Read text safely","source":"# never run"}"""
                    }
                }
                repository = graph.toolRepository
            }
            val stale = repository.create("Stale parser", listOf("txt"), "Read text", "# old source", false)
            approvePending(repository, stale.id)
            repository.recordThirdPartyFailure(stale.id, "sample_mismatch")
            scenario.openToolsTab()
            scenario.onActivity { activity ->
                val matches = ArrayList<View>()
                activity.toolsView().findViewsWithText(matches, "Relearn tool", View.FIND_VIEWS_WITH_TEXT)
                matches.single().performClick()
            }
            scenario.awaitToolsText("Review replacement")
            val pending = repository.listByName(stale.name).single { it.id != stale.id }
            assertEquals(ToolRepository.STATUS_PENDING, pending.status)
            assertEquals(stale.id, pending.predecessorId)
            val persistedStale = repository.get(stale.id)
            assertEquals(ToolRepository.STATUS_STALE, persistedStale?.status)
            assertEquals(1, persistedStale?.failureCount)
            assertEquals(0, persistedStale?.useCount)
            assertEquals(0, pending.useCount)
            assertEquals("# old source", File(stale.scriptPath).readText())
            assertEquals(1, modelCalls)
        }
    }

    @Test
    fun manualRepairCanBeCancelledAndOnlyActivatesAfterReview() {
        ActivityScenario.launch(HomeActivity::class.java).use { scenario ->
            lateinit var repository: ToolRepository
            scenario.onActivity { activity ->
                val graph = HomeActivity.graphFor(activity)
                graph.thirdPartyToolPolicy.enableAfterAcknowledgement()
                repository = graph.toolRepository
            }
            val original = repository.create("Repairable converter", listOf("txt"), "Read text", "# original", builtin = false)
            approvePending(repository, original.id)
            repository.setStatus(original.id, ToolRepository.STATUS_STALE)
            scenario.openToolsTab()

            var dialog = scenario.openCatalogDialog("Repair manually")
            scenario.onActivity {
                val editor = dialog.findViewById<android.widget.EditText>(R.id.toolRepairSource)!!
                assertEquals("# original", editor.text.toString())
                editor.setText("# discarded")
                dialog.getButton(AlertDialog.BUTTON_NEGATIVE).performClick()
            }
            assertEquals(listOf(original.id), repository.listByName(original.name).map { it.id })

            dialog = scenario.openCatalogDialog("Repair manually")
            scenario.onActivity {
                dialog.findViewById<android.widget.EditText>(R.id.toolRepairSource)!!.setText("# repaired")
                dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
            }
            scenario.awaitToolsText("Review replacement")
            val candidate = repository.listByName(original.name).single { it.id != original.id }
            assertEquals(ToolRepository.STATUS_PENDING, candidate.status)
            assertEquals("# original", File(original.scriptPath).readText())

            val review = scenario.openReview()
            val reviewText = visibleText(review.window!!.decorView)
            assertTrue(reviewText.any { it.contains("# original") })
            assertTrue(reviewText.any { it.contains("# repaired") })
            scenario.onActivity { review.getButton(AlertDialog.BUTTON_POSITIVE).performClick() }
            scenario.awaitToolStatus(repository, candidate.id, ToolRepository.STATUS_NORMAL)
            assertEquals(ToolRepository.STATUS_NORMAL, repository.get(candidate.id)?.status)
            assertEquals(ToolRepository.STATUS_STALE, repository.get(original.id)?.status)
        }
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

    private fun ActivityScenario<HomeActivity>.openReview(): AlertDialog = openCatalogDialog("Review replacement")

    private fun ActivityScenario<HomeActivity>.openCatalogDialog(action: String, toolName: String? = null): AlertDialog {
        if (action != "Delete tool") awaitToolsText(action)
        onActivity { activity ->
            val root = activity.toolsView()
            val actionView = if (toolName == null) {
                val matches = ArrayList<View>()
                root.findViewsWithText(matches, action, View.FIND_VIEWS_WITH_TEXT)
                matches.single()
            } else {
                val titleMatches = ArrayList<View>()
                root.findViewsWithText(titleMatches, toolName, View.FIND_VIEWS_WITH_TEXT)
                var row: View? = titleMatches.first()
                while (row?.parent != null && row.parent !== activity.findViewById<View>(R.id.toolsCatalogRows)) {
                    row = row.parent as? View
                }
                if (action == "Delete tool") {
                    checkNotNull(row)
                } else {
                    val matches = ArrayList<View>()
                    row?.findViewsWithText(matches, action, View.FIND_VIEWS_WITH_TEXT)
                    matches.single()
                }
            }
            if (toolName != null && action == "Delete tool") actionView.performLongClick()
            else actionView.performClick()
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

    private fun ActivityScenario<HomeActivity>.awaitToolToggle(toolId: Long, checked: Boolean, enabled: Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        var actual: Pair<Boolean, Boolean>? = null
        do {
            shadowOf(Looper.getMainLooper()).idle()
            onActivity { activity ->
                val toggle = activity.toolsView().findViewWithTag<SwitchMaterial>("tool-toggle-$toolId")
                actual = toggle?.let { it.isChecked to it.isEnabled }
            }
            if (actual == (checked to enabled)) return
            Thread.sleep(10)
        } while (System.nanoTime() < deadline)
        assertEquals("Tool $toolId switch did not settle", checked to enabled, actual)
    }

    private fun ActivityScenario<HomeActivity>.awaitToolStatus(
        repository: ToolRepository,
        toolId: Long,
        status: String,
    ) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        var actual: String? = null
        do {
            shadowOf(Looper.getMainLooper()).idle()
            onActivity { actual = repository.get(toolId)?.status }
            if (actual == status) return
            Thread.sleep(10)
        } while (System.nanoTime() < deadline)
        assertEquals("Tool $toolId did not reach status $status", status, actual)
    }

    private fun ActivityScenario<HomeActivity>.awaitToolsText(expected: String, present: Boolean = true) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        var actual = emptyList<String>()
        do {
            shadowOf(Looper.getMainLooper()).idle()
            onActivity { activity ->
                actual = visibleText(activity.toolsView())
            }
            if ((expected in actual) == present) return
            Thread.sleep(10)
        } while (System.nanoTime() < deadline)
        assertEquals("Expected presence of '$expected' in visible Tools text: $actual", present, expected in actual)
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
