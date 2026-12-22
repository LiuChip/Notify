package com.example.qqaihelper.agent

import android.content.Context
import com.example.qqaihelper.security.CapabilityPolicy

/** Keep model-visible names separate from the organizer's proposal/transaction namespace. */
internal enum class ChatCapability(vararg val tools: String) {
    CREATE(CreateScheduleTool.NAME, "confirm_schedule_proposal"),
    QUERY("query_schedule", "query_subtasks"),
    EDIT("update_schedule", "delete_schedule"),
    REMINDERS("list_reminders", "create_reminder", "update_reminder", "cancel_reminder"),
    AVAILABILITY("find_free_slots", "check_schedule_conflicts"),
    FILES("list_files", "read_file", "write_file"),
    PACKAGES("list_tools", "get_tool_info", "create_tool", "update_tool", "import_tool", "run_tool"),
    PYTHON("run_python", "install_dependency"),
    TERMINAL("execute_shell");

    companion object {
        val byName = entries.flatMap { group -> group.tools.map { it to group } }.toMap()
    }
}

/** Checked when advertising, on dispatch and again after waiting for user consent. */
class ChatToolPolicy internal constructor(context: Context, private val access: CapabilityPolicy) : AgentPermission {
    constructor(context: Context) : this(context, CapabilityPolicy.android(context))
    private val preferences = context.applicationContext.getSharedPreferences("chat_tools", Context.MODE_PRIVATE)

    var creationEnabled: Boolean
        get() = enabled(ChatCapability.CREATE)
        set(value) = setEnabled(ChatCapability.CREATE, value)

    internal fun enabled(group: ChatCapability) = access.agent(group)
    internal fun setEnabled(group: ChatCapability, enabled: Boolean) {
        preferences.edit().putBoolean(group.tools.first(), enabled).apply()
    }

    internal fun permits(tool: String): Boolean = access.chatAllowed(tool)

    override fun require(tool: String, phase: RunPhase) {
        if (phase != RunPhase.CHAT || !permits(tool)) throw AgentPermissionDenied(tool, phase)
    }
}
