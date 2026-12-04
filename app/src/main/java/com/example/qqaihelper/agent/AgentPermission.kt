package com.example.qqaihelper.agent

/** Permission gate. Model dispatch is hard-bound to PROPOSE by ToolCatalog. */
class DefaultAgentPermission : AgentPermission {
    private val readable = setOf("list_events", "list_items", "get_similar_items", "query_effective_items")
    private val staging = setOf(
        "create_event", "attach_item", "detach_item", "merge_events", "split_event", "rename_event",
        "merge_items", "delete_items", "begin_transaction"
    )

    override fun require(tool: String, phase: RunPhase) {
        val allowed = when (phase) {
            RunPhase.PROPOSE -> tool in readable || tool in staging
            RunPhase.APPLY -> tool == "commit_transaction"
            RunPhase.ROLLBACK -> tool == "rollback_transaction"
        }
        if (!allowed) throw AgentPermissionDenied(tool, phase)
    }
}
