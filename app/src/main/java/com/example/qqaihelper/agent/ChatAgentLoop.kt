package com.example.qqaihelper.agent

import com.example.qqaihelper.ai.LlmClient
import com.example.qqaihelper.ai.LlmException
import com.example.qqaihelper.ai.LlmMessage
import com.example.qqaihelper.ai.ToolCall
import com.example.qqaihelper.ai.ToolCallBuffer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.json.JSONObject

/** One chat turn. Only a provider's structured function calls can enter the CHAT catalog. */
class ChatAgentLoop(
    private val client: LlmClient,
    private val catalog: ToolCatalog,
    private val pendingAvailabilityProposal: Boolean = false,
) {
    suspend fun run(
        system: String,
        history: List<LlmMessage>,
        timeoutMs: Long,
        onContent: (String) -> Unit = {},
        onThinking: () -> Unit = {},
        onModelRequest: (Int, List<ToolDescription>) -> Unit = { _, _ -> },
        onCall: (ToolCall) -> Unit = {},
        onBeforeDispatch: suspend (ToolCall, JSONObject) -> Boolean = { _, _ -> true },
        onResult: (ToolCall, JSONObject) -> Unit = { _, _ -> },
        onBatch: (List<LlmMessage>) -> Unit = {},
    ): String {
        val transcript = history.toMutableList()
        val seen = mutableSetOf<String>()
        val results = mutableMapOf<Pair<String, String>, String>()
        var availabilityWasQueried = pendingAvailabilityProposal
        var remaining = ToolCallBuffer.MAX_CALLS
        repeat(MAX_ROUNDS) { round ->
            currentCoroutineContext().ensureActive()
            val tools = catalog.modelToolsForPrompt()
            onModelRequest(round, tools)
            val reply = client.completeAgent(system, transcript.toList(), tools, timeoutMs, onContent, onThinking)
            currentCoroutineContext().ensureActive()
            if (reply.toolCalls.isEmpty()) return reply.content
            if (round == MAX_ROUNDS - 1 || reply.toolCalls.size > remaining ||
                reply.toolCalls.any { it.id.isBlank() || !seen.add(it.id) }) {
                throw LlmException("工具调用重复或超出本轮限制")
            }
            remaining -= reply.toolCalls.size
            // Tool calls in a provider response form one batch. Gate a direct write even if
            // the model put it before the availability query in that batch.
            val availabilityQueryInBatch = reply.toolCalls.any { it.name in AVAILABILITY_QUERY_TOOLS }
            val batch = mutableListOf(reply)
            for (call in reply.toolCalls) {
                currentCoroutineContext().ensureActive()
                onCall(call)
                val result = if (tools.none { it.name == call.name }) {
                    errorResult("unknown_tool", "工具不可用，未执行。")
                } else {
                    val args = ChatToolArguments.parse(call.arguments)
                    if (args == null) {
                        errorResult("invalid_arguments", "参数不是完整的 JSON 对象，未执行。")
                    } else {
                        val key = call.name to args.toString()
                        val cached = results[key]
                        if (cached != null) JSONObject(cached).put("replayed", true)
                        else if (call.name == "create_schedule" && (availabilityWasQueried || availabilityQueryInBatch)) {
                            errorResult(
                                "confirmation_required",
                                "本轮涉及空闲时段或日程冲突查询。请先展示结果并等待用户明确选择。用户接受一项后只能调用 confirm_schedule_proposal。",
                            )
                        } else if (call.name in SIDE_EFFECT_TOOLS && !onBeforeDispatch(call, args)) {
                            errorResult("already_processed", "此操作可能已开始或已提交，为避免重复写入未再次执行。请先核对当前数据。")
                        } else dispatch(call.name, args).also {
                            if (call.name in AVAILABILITY_QUERY_TOOLS && it.optString("status") == "ok") {
                                availabilityWasQueried = true
                            }
                            if (call.name in SIDE_EFFECT_TOOLS) results[key] = it.toString()
                        }
                    }
                }
                // Record committed work synchronously before the next cancellation point.
                onResult(call, result)
                batch.add(LlmMessage("tool", result.toString(), toolCallId = call.id))
            }
            onBatch(batch)
            transcript.addAll(batch)
        }
        throw LlmException("工具调用超出本轮限制")
    }

    private suspend fun dispatch(name: String, args: JSONObject): JSONObject = try {
        catalog.dispatch(name, args)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: AgentPermissionDenied) {
        errorResult("forbidden", "工具已停用，未执行。")
    } catch (_: Exception) {
        errorResult("execution_failed", "工具执行失败，请核对实际结果，不要自动重试。")
    }

    companion object {
        private const val MAX_ROUNDS = 5
        internal val AVAILABILITY_QUERY_TOOLS = setOf("find_free_slots", "check_schedule_conflicts")
        private val SIDE_EFFECT_TOOLS = setOf(
            "create_schedule", "update_schedule", "delete_schedule", "create_reminder", "update_reminder", "cancel_reminder",
            "confirm_schedule_proposal",
            "write_file", "create_tool", "update_tool", "import_tool", "run_tool", "run_python",
            "install_dependency", "execute_shell",
        )
        internal fun errorResult(status: String, message: String): JSONObject =
            JSONObject().put("status", status).put("message", message)
    }
}
