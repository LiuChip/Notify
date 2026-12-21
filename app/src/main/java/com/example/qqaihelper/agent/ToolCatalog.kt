package com.example.qqaihelper.agent

import org.json.JSONObject

/** Name-indexed tool registry; model-facing metadata deliberately excludes implementation/source. */
class ToolCatalog private constructor(
    tools: Collection<AgentTool>,
    private val permission: AgentPermission,
    private val modelPhase: RunPhase,
    private val allowedNames: List<String>,
) {
    constructor(tools: Collection<AgentTool>, permission: AgentPermission) :
        this(tools, permission, RunPhase.PROPOSE, CANONICAL_NAMES)

    private val byName: Map<String, AgentTool>

    init {
        require(tools.map { it.name }.distinct().size == tools.size) { "Duplicate agent tool name" }
        byName = tools.associateBy { it.name }
        require(byName.keys.all { it in allowedNames }) { "Tool not in canonical catalog" }
    }

    fun require(name: String): AgentTool = byName[name] ?: throw NoSuchElementException("Unknown tool: $name")

    fun names(): List<String> = allowedNames.filter { it in byName }

    fun namesForPrompt(): List<ToolDescription> = names().map { tool ->
        val item = require(tool)
        ToolDescription(item.name, item.arguments, item.description)
    }

    fun modelToolsForPrompt(): List<ToolDescription> = namesForPrompt().filter { tool ->
        try {
            permission.require(tool.name, modelPhase)
            true
        } catch (_: AgentPermissionDenied) {
            false
        }
    }

    /** Model route has no phase or transaction-id parameter and cannot change catalogs. */
    suspend fun dispatch(name: String, args: JSONObject): JSONObject = dispatchInternal(name, args, modelPhase)

    /** Trusted in-app path; never expose this method to model function-call dispatch. */
    suspend fun dispatchTrusted(name: String, args: JSONObject, phase: RunPhase): JSONObject {
        require(phase == RunPhase.APPLY || phase == RunPhase.ROLLBACK) { "Trusted dispatch is only for APPLY/ROLLBACK" }
        return dispatchInternal(name, args, phase)
    }

    private suspend fun dispatchInternal(name: String, args: JSONObject, phase: RunPhase): JSONObject {
        permission.require(name, phase)
        val tool = require(name)
        if (phase == RunPhase.CHAT && !ChatToolSchema.accepts(tool.arguments, args)) {
            return JSONObject().put("status", "invalid_arguments")
                .put("message", "参数不符合工具声明的结构，未执行。")
        }
        return tool.execute(JSONObject(args.toString()))
    }

    companion object {
        fun chat(tools: Collection<AgentTool>, permission: AgentPermission = DefaultAgentPermission()) =
            ToolCatalog(tools, permission, RunPhase.CHAT, ChatCapability.byName.keys.toList())

        val CANONICAL_NAMES = listOf(
            "list_events", "create_event", "attach_item", "detach_item", "merge_events", "split_event",
            "rename_event", "list_items", "get_similar_items", "merge_items", "delete_items",
            "begin_transaction", "commit_transaction", "rollback_transaction", "query_effective_items"
        )
    }
}
