package com.example.qqaihelper.ui

import android.app.Dialog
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
            val dialog = scenario.openCatalogDialog("Delete tool", tool.id, longPress = true)
            assertTrue("Delete confirmation should appear", dialog.isShowing)
            scenario.onActivity { dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick() }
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
                val panel = activity.findViewById<View>(R.id.toolsImportPanel)
                assertFalse(panel.visibility == View.VISIBLE)
                activity.findViewById<View>(R.id.toolsImportButton).performClick()
                assertEquals(View.VISIBLE, panel.visibility)
                assertFalse(activity.findViewById<View>(R.id.toolsImportFileButton).isEnabled)
                assertFalse(activity.findViewById<View>(R.id.toolsImportUrlButton).isEnabled)
                assertEquals(
                    activity.getString(R.string.tools_import_disabled_notice),
                    activity.findViewById<TextView>(R.id.toolsImportNotice).text.toString(),
                )
                HomeActivity.graphFor(activity).thirdPartyToolPolicy.enableAfterAcknowledgement()
            }

            scenario.recreate()
            scenario.awaitToolsText("Imports enter pending review; scripts are never run during import.")
            scenario.onActivity { activity ->
                assertTrue(activity.findViewById<View>(R.id.toolsImportFileButton).isEnabled)
                assertTrue(activity.findViewById<View>(R.id.toolsImportUrlButton).isEnabled)
            }
        }
    }

    @Test
    fun failedImportKeepsEditableUrlForRetryAndRecreation() {
        val context = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
        HomeActivity.graphFor(context).thirdPartyToolPolicy.enableAfterAcknowledgement()
        // Invalid percent encoding is rejected by ToolImporter before opening any network connection.
        val url = "https://example.invalid/%zz"
        ActivityScenario.launch(HomeActivity::class.java).use { scenario ->
            scenario.openToolsTab()
            scenario.onActivity { activity ->
                activity.findViewById<View>(R.id.toolsImportButton).performClick()
                activity.findViewById<View>(R.id.toolsImportUrlButton).performClick()
                activity.findViewById<TextView>(R.id.toolsUrlInput).text = url
                activity.findViewById<View>(R.id.toolsUrlConfirm).performClick()
            }
            scenario.awaitToolsText(context.getString(R.string.tools_import_failed))
            scenario.awaitToolsText(url)
            scenario.recreate()
            scenario.awaitToolsText(url)
            scenario.onActivity { activity ->
                assertTrue(activity.findViewById<View>(R.id.toolsUrlConfirm).isEnabled)
                activity.findViewById<View>(R.id.toolsUrlConfirm).performClick()
            }
            scenario.awaitToolsText(context.getString(R.string.tools_import_failed))
            assertTrue(HomeActivity.graphFor(context).toolRepository.listByLru().isEmpty())
        }
    }

    @Test
    @Config(sdk = [35], qualifiers = "zh-rCN")
    fun packagedConvertersUseLocalizedNamesWithoutRenamingUserTools() {
        val context = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
        val repository = HomeActivity.graphFor(context).toolRepository
        val builtIn = repository.create("Built-in PDF text extractor", listOf("pdf"), "Extract text", "# builtin", true)
        val custom = repository.create("Course notes", listOf("pdf"), "Read notes", "# custom", false)
        ActivityScenario.launch(HomeActivity::class.java).use { scenario ->
            scenario.openToolsTab()
            scenario.awaitToolsText("提取 PDF 文本")
            scenario.awaitToolsText(custom.name)
            val page = scenario.openDetails(builtIn.id)
            assertTrue(context.getString(R.string.tools_pdf_description) in visibleText(page.body))
            assertEquals(builtIn.name, repository.get(builtIn.id)?.name)
        }
    }

    @Test
    fun savingPermissionsReturnsToSameDetailsWithUpdatedStatus() {
        val context = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
        val graph = HomeActivity.graphFor(context)
        val tool = graph.toolRepository.create("Notes", listOf("txt"), "Read notes", "# fixture", true)
        ActivityScenario.launch(HomeActivity::class.java).use { scenario ->
            scenario.openToolsTab()
            val page = scenario.openDetails(tool.id)
            scenario.onActivity { activity ->
                val links = ArrayList<View>()
                page.body.findViewsWithText(links, activity.getString(R.string.tools_chat_access), View.FIND_VIEWS_WITH_TEXT)
                links.single().performClick()
            }
            shadowOf(Looper.getMainLooper()).idle()
            scenario.onActivity { activity ->
                val permissions = ShadowDialog.getLatestDialog() as ToolsPage
                assertTrue(page.isShowing && page !== permissions)
                permissions.body.findViewWithTag<SwitchMaterial>("permission-FILES").isChecked = true
                permissions.body.findViewWithTag<SwitchMaterial>("permission-PACKAGES").isChecked = true
                val actions = ArrayList<View>()
                permissions.body.findViewsWithText(actions, activity.getString(R.string.tools_save_changes), View.FIND_VIEWS_WITH_TEXT)
                actions.single().performClick()
            }
            shadowOf(Looper.getMainLooper()).idle()
            assertTrue(page.isShowing)
            assertTrue(context.getString(R.string.tools_chat_on) in visibleText(page.body))
            assertEquals(tool, graph.toolRepository.get(tool.id))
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
                assertTrue("Pending review · .docx, .odt" in visibleText(catalog))
                assertFalse(tool.description in visibleText(catalog))
                val link = catalog.findViewWithTag<View>("tool-details-${tool.id}")
                assertTrue(link.isLongClickable)
                assertFalse(catalog.findViewWithTag<View>("tool-toggle-${tool.id}").isEnabled)
            }
            val page = scenario.openDetails(tool.id)
            val info = visibleText(page.body)
            assertTrue(info.containsAll(listOf(tool.description, ".docx, .odt", "Source", "Third-party tool",
                "Version", "Author", "Not provided", "Access", "Last failure", "Security settings", "Delete tool")))
            assertFalse("Review new tool" in info)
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
        val page = scenario.openDetails(candidate.id)
        scenario.onActivity { activity ->
            val root = activity.toolsView()
            val approvalText = activity.getString(R.string.tools_replacement_approved, "local-device-user", approval.approvedAt)
            assertTrue(approvalText in visibleText(page.body))
            page.dismiss()
            val toggle = root.findViewWithTag<SwitchMaterial>("tool-toggle-${candidate.id}")
            assertTrue(toggle.isChecked)
            assertTrue(toggle.isEnabled)
            toggle.isChecked = false
            assertTrue(toggle.isChecked)
            val prompt = ShadowDialog.getLatestDialog() as AlertDialog
            prompt.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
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
        val before = scenario.openDetails(candidate.id)
        assertTrue("Review replacement" in visibleText(before.body))
        scenario.onActivity { before.dismiss() }
        repository.setStatus(checkNotNull(candidate.predecessorId), ToolRepository.STATUS_NORMAL)

        scenario.recreate()
        scenario.openToolsTab()
        val page = scenario.openDetails(candidate.id)
        assertTrue(candidate.description in visibleText(page.body))
        assertTrue("Review action shown for an active predecessor", "Review replacement" !in visibleText(page.body))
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
        val page = scenario.openDetails(candidate.id)
        assertTrue(candidate.description in visibleText(page.body))
        assertTrue("Review action shown despite an approved sibling", "Review replacement" !in visibleText(page.body))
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
            val page = scenario.openDetails(stale.id)
            val text = visibleText(page.body)
            assertTrue("Repair manually" in text)
            assertTrue("Relearn tool" in text)
            assertTrue("Delete tool" in text)
            scenario.onActivity { activity ->
                val root = activity.toolsView()
                assertFalse("Delete tool" in visibleText(root))
                assertTrue(root.findViewWithTag<View>("tool-details-${stale.id}").isLongClickable)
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
            var dialog = scenario.openCatalogDialog("Review new tool", pending.id)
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
            val dialog = scenario.openCatalogDialog("Review new tool", pending.id)
            scenario.onActivity {
                assertFalse(dialog.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled)
            }
            scenario.onActivity {
                val scroll = (dialog as ToolsPage).scroll
                scroll.fullScroll(View.FOCUS_DOWN)
                dialog.findViewById<android.widget.CheckBox>(R.id.toolPendingReviewAcknowledgement)!!.isChecked = true
                assertTrue(dialog.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled)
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
            val page = scenario.openDetails(builtin.id)
            scenario.onActivity {
                val text = visibleText(page.body)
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

            var dialog = scenario.openCatalogDialog("Delete tool", original.id)
            val prompt = visibleText(dialog.window!!.decorView)
            assertTrue(prompt.any { it.contains("2 linked versions") })
            assertTrue(prompt.any { it.contains("cannot be undone") })
            scenario.onActivity { dialog.getButton(AlertDialog.BUTTON_NEGATIVE).performClick() }
            assertTrue(repository.get(original.id) != null)
            assertTrue(repository.get(candidate.id) != null)

            dialog = scenario.openCatalogDialog("Delete tool", original.id)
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
            val prompt = scenario.openCatalogDialog("Relearn tool", stale.id)
            assertEquals(0, modelCalls)
            scenario.onActivity { prompt.getButton(AlertDialog.BUTTON_POSITIVE).performClick() }
            scenario.awaitPendingReplacement()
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

            var dialog = scenario.openCatalogDialog("Repair manually", original.id)
            scenario.onActivity {
                val editor = dialog.findViewById<android.widget.EditText>(R.id.toolRepairSource)!!
                assertEquals("# original", editor.text.toString())
                editor.setText("# discarded")
                dialog.getButton(AlertDialog.BUTTON_NEGATIVE).performClick()
            }
            assertEquals(listOf(original.id), repository.listByName(original.name).map { it.id })

            dialog = scenario.openCatalogDialog("Repair manually", original.id)
            scenario.onActivity {
                dialog.findViewById<android.widget.EditText>(R.id.toolRepairSource)!!.setText("# repaired")
                dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
            }
            scenario.awaitPendingReplacement()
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

    private fun ActivityScenario<HomeActivity>.awaitPendingReplacement(): Long {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        do {
            shadowOf(Looper.getMainLooper()).idle()
            var pending: Long? = null
            onActivity { activity ->
                pending = HomeActivity.graphFor(activity).toolRepository.listByLru().singleOrNull {
                    it.status == ToolRepository.STATUS_PENDING && it.predecessorId != null
                }?.id
            }
            pending?.let { return it }
            Thread.sleep(10)
        } while (System.nanoTime() < deadline)
        error("No pending replacement")
    }

    private fun ActivityScenario<HomeActivity>.openReview(): Dialog =
        openCatalogDialog("Review replacement", awaitPendingReplacement())

    private fun ActivityScenario<HomeActivity>.openDetails(toolId: Long): ToolsPage {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        do {
            shadowOf(Looper.getMainLooper()).idle()
            var page: ToolsPage? = null
            onActivity { activity ->
                val link = activity.toolsView().findViewWithTag<View>("tool-details-$toolId")
                if (link != null) {
                    link.performClick()
                    page = ShadowDialog.getLatestDialog() as? ToolsPage
                }
            }
            page?.let { if (it.isShowing) return it }
            Thread.sleep(10)
        } while (System.nanoTime() < deadline)
        error("No details for tool $toolId")
    }

    private fun Dialog.getButton(which: Int): View {
        if (this is AlertDialog) return getButton(which)
        return requireNotNull(findViewById(when (which) {
            AlertDialog.BUTTON_POSITIVE -> android.R.id.button1
            AlertDialog.BUTTON_NEGATIVE -> R.id.toolsBack
            AlertDialog.BUTTON_NEUTRAL -> android.R.id.button3
            else -> error("Unknown action $which")
        }))
    }

    private fun ActivityScenario<HomeActivity>.openCatalogDialog(
        action: String,
        toolId: Long,
        longPress: Boolean = false,
    ): Dialog {
        val page = if (longPress) null else openDetails(toolId)
        if (longPress) awaitToolToggle(toolId, checked = false, enabled = false)
        onActivity { activity ->
            if (page == null) {
                activity.toolsView().findViewWithTag<View>("tool-details-$toolId").performLongClick()
            } else {
                val matches = ArrayList<View>()
                page.body.findViewsWithText(matches, action, View.FIND_VIEWS_WITH_TEXT)
                matches.single().performClick()
            }
        }
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        do {
            shadowOf(Looper.getMainLooper()).idle()
            val dialog = ShadowDialog.getLatestDialog()
            if (dialog != null && dialog !== page && dialog.isShowing) return dialog
            Thread.sleep(10)
        } while (System.nanoTime() < deadline)
        error("Action did not open: $action")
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

    private fun visibleText(view: View): List<String> = when {
        view.visibility != View.VISIBLE -> emptyList()
        view is TextView -> listOf(view.text.toString())
        view is ViewGroup -> (0 until view.childCount).flatMap { visibleText(view.getChildAt(it)) }
        else -> emptyList()
    }
}
