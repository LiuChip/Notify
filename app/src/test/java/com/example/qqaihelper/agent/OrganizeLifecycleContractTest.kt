package com.example.qqaihelper.agent

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.qqaihelper.data.AppGraph
import com.example.qqaihelper.ui.OrganizeProposalTools
import kotlinx.coroutines.runBlocking
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.fail
import org.junit.Test

/** Guards the organizer's critical trust boundary: lifecycle is not a model-callable tool. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class OrganizeLifecycleContractTest {
    @Test fun modelCannotBeginCommitOrRollbackTransactions() = runBlocking {
        val graph = AppGraph(ApplicationProvider.getApplicationContext<Context>())
        try {
            val catalog = OrganizeProposalTools(graph, DefaultAgentPermission()).catalog
            assertFalse(catalog.names().any { it in LIFECYCLE_TOOLS })
            assertFalse(catalog.modelToolsForPrompt().any { it.name in LIFECYCLE_TOOLS })
            for (name in LIFECYCLE_TOOLS) {
                try {
                    catalog.dispatch(name, JSONObject())
                    fail("Model must not invoke $name")
                } catch (_: AgentPermissionDenied) {
                    // Commit and rollback are rejected before tool lookup.
                } catch (_: NoSuchElementException) {
                    assertEquals("begin_transaction", name)
                }
            }
        } finally {
            graph.close()
        }
    }

    @Test fun onlyTrustedMatchingUiPhaseCanCommitOrRollback() = runBlocking {
        val commit = CountingTool("commit_transaction")
        val rollback = CountingTool("rollback_transaction")
        val catalog = ToolCatalog(listOf(commit, rollback), DefaultAgentPermission())
        val args = JSONObject()

        try {
            catalog.dispatchTrusted("commit_transaction", args, RunPhase.ROLLBACK)
            fail("Commit must require the APPLY phase")
        } catch (_: AgentPermissionDenied) { }
        try {
            catalog.dispatchTrusted("rollback_transaction", args, RunPhase.APPLY)
            fail("Rollback must require the ROLLBACK phase")
        } catch (_: AgentPermissionDenied) { }
        assertEquals(0, commit.calls)
        assertEquals(0, rollback.calls)

        catalog.dispatchTrusted("commit_transaction", args, RunPhase.APPLY)
        catalog.dispatchTrusted("rollback_transaction", args, RunPhase.ROLLBACK)
        assertEquals(1, commit.calls)
        assertEquals(1, rollback.calls)
    }

    private class CountingTool(override val name: String) : AgentTool {
        override val arguments = "{}"
        override val description = "Organizer lifecycle contract test"
        var calls = 0
        override suspend fun execute(args: JSONObject): JSONObject {
            calls++
            return JSONObject().put("ok", true)
        }
    }

    private companion object {
        val LIFECYCLE_TOOLS = setOf("begin_transaction", "commit_transaction", "rollback_transaction")
    }
}
