package com.example.qqaihelper.agent

import com.example.qqaihelper.ai.LlmClient
import com.example.qqaihelper.ai.LlmMessage
import com.example.qqaihelper.ai.ToolCall
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ChatAgentLoopTest {
    @Test fun nestedObjectsAndArraysAreParsedValidatedAndCorrelatedWithTheirToolResult() = runBlocking {
        val observed = mutableListOf<String>()
        val tool = object : AgentTool {
            override val name = "query_schedule"
            override val description = "Fixture tool with nested input"
            override val arguments = """{
                "type":"object","additionalProperties":false,"required":["filter"],
                "properties":{"filter":{"type":"object","additionalProperties":false,
                    "required":["labels","minimum_score"],"properties":{
                        "labels":{"type":"array","minItems":1,"items":{"type":"string"}},
                        "minimum_score":{"type":"number","minimum":0,"maximum":1}
                    }}}
            }""".trimIndent()

            override suspend fun execute(args: JSONObject): JSONObject {
                val filter = args.getJSONObject("filter")
                observed += filter.getJSONArray("labels").getString(0)
                observed += filter.getDouble("minimum_score").toString()
                return JSONObject().put("status", "ok").put("message", "query complete")
            }
        }
        val call = ToolCall(
            "nested-42", "query_schedule",
            """{"filter":{"labels":["exam","urgent"],"minimum_score":0.75}}""",
        )
        val client = ScriptedClient(listOf(LlmMessage("assistant", "", listOf(call)), LlmMessage("assistant", "Done")))
        val catalog = ToolCatalog.chat(listOf(tool), DefaultAgentPermission())
        var storedBatch: List<LlmMessage> = emptyList()

        assertEquals("Done", ChatAgentLoop(client, catalog).run(
            "system", listOf(LlmMessage("user", "Find urgent exams")), 1_000,
            onBatch = { storedBatch = it },
        ))
        assertEquals(listOf("exam", "0.75"), observed)
        assertEquals("nested-42", storedBatch.last().toolCallId)
        assertEquals("ok", JSONObject(storedBatch.last().content).getString("status"))
    }

    @Test fun schemaMismatchAndMalformedDuplicateJsonAreRejectedBeforeToolExecution() = runBlocking {
        var calls = 0
        val tool = object : AgentTool {
            override val name = "query_schedule"
            override val description = "Strict fixture"
            override val arguments = """{"type":"object","additionalProperties":false,"required":["item_id"],"properties":{"item_id":{"type":"integer","minimum":1}}}"""
            override suspend fun execute(args: JSONObject): JSONObject {
                calls++
                return JSONObject().put("status", "ok")
            }
        }
        val catalog = ToolCatalog.chat(listOf(tool), DefaultAgentPermission())
        val malformed = ChatToolArguments.parse("""{"item_id":1,"item_id":2}""")
        assertNull(malformed)
        val wrongType = catalog.dispatch("query_schedule", JSONObject().put("item_id", "1"))
        assertEquals("invalid_arguments", wrongType.getString("status"))
        val outOfRange = catalog.dispatch("query_schedule", JSONObject().put("item_id", 0))
        assertEquals("invalid_arguments", outOfRange.getString("status"))
        assertEquals(0, calls)
        assertFalse(ChatToolSchema.accepts(tool.arguments, JSONObject().put("item_id", JSONObject.NULL)))
        assertTrue(ChatToolSchema.accepts(tool.arguments, JSONObject().put("item_id", 1)))
    }

    private class ScriptedClient(private val replies: List<LlmMessage>) : LlmClient {
        private var index = 0
        override suspend fun complete(system: String, user: String, timeoutMs: Long): String = error("Agent path expected")
        override suspend fun completeAgent(
            system: String,
            messages: List<LlmMessage>,
            tools: List<ToolDescription>,
            timeoutMs: Long,
            onContent: (String) -> Unit,
            onThinking: () -> Unit,
        ): LlmMessage = replies[index++]
    }
}
