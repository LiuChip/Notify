package com.example.qqaihelper.agent

import org.json.JSONObject

/** Name-indexed tool registry; model-facing metadata deliberately excludes implementation/source. */
class ToolCatalog(tools: Collection<AgentTool>, private val permission: AgentPermission) {
    private val byName: Map<String, AgentTool>

    init {
        require(tools.map { it.name }.distinct().size == tools.size) { "Duplicate agent tool name" }
        byName = tools.associateBy { it.name }
        require(byName.keys.all { it in CANONICAL_NAMES }) { "Tool not in canonical catalog" }
    }

    fun require(name: String): AgentTool = byName[name] ?: throw NoSuchElementException("Unknown tool: $name")

    fun names(): List<String> = CANONICAL_NAMES.filter { it in byName }

    fun namesForPrompt(): List<ToolDescription> = names().map { tool ->
        val item = require(tool)
        ToolDescription(item.name, item.arguments, item.description)
    }

    fun modelToolsForPrompt(): List<ToolDescription> = namesForPrompt().filter { tool ->
        try {
            permission.require(tool.name, RunPhase.PROPOSE)
            true
        } catch (_: AgentPermissionDenied) {
            false
        }
    }

    /** Model route has no phase or transaction-id parameter and is always PROPOSE. */
    suspend fun dispatch(name: String, args: JSONObject): JSONObject = dispatchInternal(name, args, RunPhase.PROPOSE)

    /** Trusted in-app path; never expose this method to model function-call dispatch. */
    suspend fun dispatchTrusted(name: String, args: JSONObject, phase: RunPhase): JSONObject {
        require(phase != RunPhase.PROPOSE) { "Trusted dispatch is only for APPLY/ROLLBACK" }
        return dispatchInternal(name, args, phase)
    }

    private suspend fun dispatchInternal(name: String, args: JSONObject, phase: RunPhase): JSONObject {
        permission.require(name, phase)
        return require(name).execute(JSONObject(args.toString()))
    }

    companion object {
        val CANONICAL_NAMES = listOf(
            "list_events", "create_event", "attach_item", "detach_item", "merge_events", "split_event",
            "rename_event", "list_items", "get_similar_items", "merge_items", "delete_items",
            "begin_transaction", "commit_transaction", "rollback_transaction", "query_effective_items"
        )
    }
}
