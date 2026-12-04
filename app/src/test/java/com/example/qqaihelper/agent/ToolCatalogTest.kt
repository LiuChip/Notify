package com.example.qqaihelper.agent

import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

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
        val target = StubTool("commit_transaction")
        val catalog = ToolCatalog(listOf(target), DenyCommitPermission)
        try {
            catalog.dispatch("commit_transaction", JSONObject("{}"))
            fail("model dispatch must deny commit")
        } catch (_: AgentPermissionDenied) { }
        assertEquals(0, target.calls)
        try {
            catalog.dispatch("unknown", JSONObject("{}"))
            fail("unknown tools must fail")
        } catch (_: NoSuchElementException) { }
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
    private object DenyCommitPermission : AgentPermission {
        override fun require(tool: String, phase: RunPhase) {
            if (tool == "commit_transaction" || phase != RunPhase.PROPOSE) throw AgentPermissionDenied(tool, phase)
        }
    }
}
