package com.example.qqaihelper.agent

import android.util.JsonReader
import android.util.JsonToken
import com.example.qqaihelper.ai.LlmClient
import com.example.qqaihelper.ai.LlmException
import com.example.qqaihelper.ai.LlmMessage
import com.example.qqaihelper.ai.ToolCall
import com.example.qqaihelper.ai.ToolCallBuffer
import java.io.StringReader
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.json.JSONObject

/** One chat turn. Only a provider's structured function calls can enter the CHAT catalog. */
class ChatAgentLoop(private val client: LlmClient, private val catalog: ToolCatalog) {
    suspend fun run(
        system: String,
        history: List<LlmMessage>,
        timeoutMs: Long,
        onContent: (String) -> Unit = {},
        onThinking: () -> Unit = {},
        onCall: (ToolCall) -> Unit = {},
        onResult: (JSONObject) -> Unit = {},
        onBatch: (List<LlmMessage>) -> Unit = {},
    ): String {
        val transcript = history.toMutableList()
        val seen = mutableSetOf<String>()
        val results = mutableMapOf<Pair<String, Map<String, Any>>, String>()
        var remaining = ToolCallBuffer.MAX_CALLS
        repeat(MAX_ROUNDS) { round ->
            currentCoroutineContext().ensureActive()
            val tools = catalog.modelToolsForPrompt()
            val reply = client.completeAgent(system, transcript.toList(), tools, timeoutMs, onContent, onThinking)
            currentCoroutineContext().ensureActive()
            if (reply.toolCalls.isEmpty()) return reply.content
            if (round == MAX_ROUNDS - 1 || reply.toolCalls.size > remaining ||
                reply.toolCalls.any { it.id.isBlank() || !seen.add(it.id) }) {
                throw LlmException("工具调用重复或超出本轮限制")
            }
            remaining -= reply.toolCalls.size
            val batch = mutableListOf(reply)
            for (call in reply.toolCalls) {
                currentCoroutineContext().ensureActive()
                onCall(call)
                val result = if (tools.none { it.name == call.name }) {
                    errorResult("unknown_tool", "工具不可用，未执行。")
                } else {
                    val args = parseArguments(call.arguments)
                    if (args == null) {
                        errorResult("invalid_arguments", "参数不是完整的 JSON 对象，未执行。")
                    } else {
                        val key = call.name to args
                        val cached = results[key]
                        if (cached != null) JSONObject(cached).put("replayed", true)
                        else dispatch(call.name, JSONObject(args)).also {
                            if (call.name == CreateScheduleTool.NAME) results[key] = it.toString()
                        }
                    }
                }
                // Record committed work synchronously before the next cancellation point.
                onResult(result)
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

    // Chat currently accepts flat, typed scalar arguments only. Reject duplicate keys and
    // trailing input before Android's permissive JSONObject parser can reinterpret them.
    private fun parseArguments(raw: String): Map<String, Any>? = try {
        JsonReader(StringReader(raw)).use { reader ->
            val result = mutableMapOf<String, Any>()
            reader.beginObject()
            while (reader.hasNext()) {
                val key = reader.nextName()
                require(key !in result)
                result[key] = when (reader.peek()) {
                    JsonToken.STRING -> reader.nextString()
                    JsonToken.NUMBER -> reader.nextDouble().also { require(it.isFinite()) }
                    JsonToken.BOOLEAN -> reader.nextBoolean()
                    JsonToken.NULL -> { reader.nextNull(); JSONObject.NULL }
                    else -> throw IllegalArgumentException()
                }
            }
            reader.endObject()
            require(reader.peek() == JsonToken.END_DOCUMENT)
            result
        }
    } catch (_: Exception) { null }

    companion object {
        private const val MAX_ROUNDS = 5
        internal fun errorResult(status: String, message: String): JSONObject =
            JSONObject().put("status", status).put("message", message)
    }
}
