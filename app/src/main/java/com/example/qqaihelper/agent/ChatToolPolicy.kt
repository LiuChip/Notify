package com.example.qqaihelper.agent

import android.content.Context

/** Checked both when advertising the tool and at dispatch, even for an in-flight request. */
class ChatToolPolicy(context: Context) : AgentPermission {
    private val preferences = context.applicationContext.getSharedPreferences("chat_tools", Context.MODE_PRIVATE)
    private val base = DefaultAgentPermission()

    var creationEnabled: Boolean
        get() = preferences.getBoolean(CreateScheduleTool.NAME, true)
        set(enabled) { preferences.edit().putBoolean(CreateScheduleTool.NAME, enabled).apply() }

    override fun require(tool: String, phase: RunPhase) {
        base.require(tool, phase)
        if (phase != RunPhase.CHAT || !creationEnabled) throw AgentPermissionDenied(tool, phase)
    }
}
