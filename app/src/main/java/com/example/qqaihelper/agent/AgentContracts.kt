package com.example.qqaihelper.agent

import org.json.JSONObject

enum class RunPhase { PROPOSE, APPLY, ROLLBACK, CHAT }

data class ToolDescription(val name: String, val arguments: String, val description: String)

interface AgentTool {
    val name: String
    val arguments: String
    val description: String
    suspend fun execute(args: JSONObject): JSONObject
}

interface AgentPermission {
    fun require(tool: String, phase: RunPhase)
}

class AgentPermissionDenied(tool: String, phase: RunPhase) : SecurityException("Tool '$tool' is not permitted during $phase")

data class RunProgress(val runId: Long, val status: RunStatus, val round: Int, val message: String)

enum class RunStatus { IDLE, PROPOSING, PREVIEW, APPLYING, APPLIED, ROLLED_BACK, FAILED }

data class RunState(
    val runId: Long = 0L,
    val status: RunStatus = RunStatus.IDLE,
    val round: Int = 0,
    val message: String = ""
)
