package com.example.qqaihelper.agent

import android.content.Context
import com.example.qqaihelper.tools.ThirdPartyToolPolicy

/** Keep model-visible names separate from the organizer's proposal/transaction namespace. */
internal enum class ChatCapability(vararg val tools: String) {
    CREATE(CreateScheduleTool.NAME),
    QUERY("query_schedule"),
    EDIT("update_schedule", "delete_schedule"),
    FILES("list_files", "read_file", "write_file"),
    PACKAGES("list_tools", "get_tool_info", "create_tool", "update_tool", "import_tool", "run_tool"),
    PYTHON("run_python", "install_dependency"),
    TERMINAL("execute_shell");

    companion object {
        val byName = entries.flatMap { group -> group.tools.map { it to group } }.toMap()
    }
}

/** Checked when advertising, on dispatch and again after waiting for user consent. */
class ChatToolPolicy(context: Context) : AgentPermission {
    private val preferences = context.applicationContext.getSharedPreferences("chat_tools", Context.MODE_PRIVATE)
    private val thirdParty = ThirdPartyToolPolicy(context)

    var creationEnabled: Boolean
        get() = enabled(ChatCapability.CREATE)
        set(value) = setEnabled(ChatCapability.CREATE, value)

    internal fun enabled(group: ChatCapability) = preferences.getBoolean(group.tools.first(), group == ChatCapability.CREATE)
    internal fun setEnabled(group: ChatCapability, enabled: Boolean) {
        preferences.edit().putBoolean(group.tools.first(), enabled).apply()
    }

    internal fun permits(tool: String): Boolean {
        val group = ChatCapability.byName[tool] ?: return false
        if (!enabled(group)) return false
        if (tool in setOf("run_tool", "import_tool") && !enabled(ChatCapability.FILES)) return false
        if (tool in setOf("create_tool", "import_tool", "update_tool") && !thirdParty.isEnabled()) return false
        return true
    }

    override fun require(tool: String, phase: RunPhase) {
        if (phase != RunPhase.CHAT || !permits(tool)) throw AgentPermissionDenied(tool, phase)
    }
}
