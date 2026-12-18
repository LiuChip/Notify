package com.example.qqaihelper.agent

import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ToolCatalogTest {
    @Test fun canonicalCatalogContainsFifteenNames() {
        assertEquals(15, ToolCatalog.CANONICAL_NAMES.size)
        assertEquals(listOf("list_events", "create_event", "attach_item", "detach_item", "merge_events", "split_event", "rename_event", "list_items", "get_similar_items", "merge_items", "delete_items", "begin_transaction", "commit_transaction", "rollback_transaction", "query_effective_items"), ToolCatalog.CANONICAL_NAMES)
    }

    @Test fun exposesCanonicalCatalogWithoutImplementationDetails() = runBlocking {
        val tools = listOf(
            StubTool("list_events"), StubTool("create_event"), StubTool("attach_item"),
            StubTool("detach_item"), StubTool("merge_events"), StubTool("split_event"),
            StubTool("rename_event"), StubTool("list_items"), StubTool("get_similar_items"),
            StubTool("merge_items"), StubTool("delete_items"), StubTool("begin_transaction"),
            StubTool("commit_transaction"), StubTool("rollback_transaction"),
            StubTool("query_effective_items")
        )
        val catalog = ToolCatalog(tools, AllowNoneForPropose)
        val prompt = catalog.namesForPrompt()
        assertEquals(ToolCatalog.CANONICAL_NAMES, prompt.map { it.name })
        assertTrue(prompt.all { it.arguments.isNotBlank() && it.description.isNotBlank() })
        assertFalse(prompt.any { it.toString().contains("implementation") })
        assertEquals(ToolCatalog.CANONICAL_NAMES, catalog.names())
    }

    @Test fun modelDispatchCannotSelectTrustedPhaseOrTransaction() = runBlocking {
        val begin = StubTool("begin_transaction")
        val commit = StubTool("commit_transaction")
        val rollback = StubTool("rollback_transaction")
        val create = StubTool("create_event")
        val catalog = ToolCatalog(listOf(begin, commit, rollback, create), DefaultAgentPermission())
        val args = JSONObject("{}")
        assertEquals(listOf("create_event"), catalog.modelToolsForPrompt().map { it.name })

        for (tool in listOf(begin, commit, rollback)) {
            try {
                catalog.dispatch(tool.name, args)
                fail("model dispatch must deny ${tool.name}")
            } catch (_: AgentPermissionDenied) { }
            assertEquals(0, tool.calls)
        }
        catalog.dispatch(create.name, args)
        assertEquals(1, create.calls)
        catalog.dispatchTrusted(commit.name, args, RunPhase.APPLY)
        catalog.dispatchTrusted(rollback.name, args, RunPhase.ROLLBACK)
        assertEquals(1, commit.calls)
        assertEquals(1, rollback.calls)
        try {
            catalog.dispatchTrusted(commit.name, args, RunPhase.ROLLBACK)
            fail("rollback phase must deny commit")
        } catch (_: AgentPermissionDenied) { }
        assertEquals(1, commit.calls)
    }

    @Test fun rejectsUnknownAndDuplicateToolRegistrations() {
        assertThrows(IllegalArgumentException::class.java) {
            ToolCatalog(listOf(StubTool("unknown")), DefaultAgentPermission())
        }
        assertThrows(IllegalArgumentException::class.java) {
            ToolCatalog(List(2) { StubTool("list_events") }, DefaultAgentPermission())
        }
        val catalog = ToolCatalog(emptyList(), DefaultAgentPermission())
        assertThrows(NoSuchElementException::class.java) { catalog.require("unknown") }
    }

    @Test fun chatChecksItsOwnAllowlistBeforeAdvertisingAndAgainBeforeDispatch() = runBlocking {
        val policy = ChatToolPolicy(androidx.test.core.app.ApplicationProvider.getApplicationContext())
        val tool = StubTool("create_schedule")
        val catalog = ToolCatalog.chat(listOf(tool), policy)
        assertThrows(IllegalArgumentException::class.java) { ToolCatalog.chat(listOf(StubTool("commit_transaction"))) }
        assertThrows(IllegalArgumentException::class.java) { ToolCatalog(listOf(tool), DefaultAgentPermission()) }
        assertEquals(listOf(tool.name), catalog.modelToolsForPrompt().map { it.name })
        policy.creationEnabled = false
        try {
            assertTrue(catalog.modelToolsForPrompt().isEmpty())
            val failure = runCatching { catalog.dispatch(tool.name, JSONObject()) }.exceptionOrNull()
            assertTrue(failure is AgentPermissionDenied)
            assertEquals(0, tool.calls)
        } finally { policy.creationEnabled = true }
    }

    private class StubTool(override val name: String) : AgentTool {
        override val arguments = "{}"
        override val description = "Safe test tool"
        var calls = 0
        override suspend fun execute(args: JSONObject): JSONObject { calls++; return JSONObject("{\"ok\":true}") }
    }

    private object AllowNoneForPropose : AgentPermission {
        override fun require(tool: String, phase: RunPhase) = Unit
    }
}
