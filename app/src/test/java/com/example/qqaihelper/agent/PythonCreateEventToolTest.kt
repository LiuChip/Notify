package com.example.qqaihelper.agent

import java.io.File
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PythonCreateEventToolTest {
    private val script = File("organize_create_event.py").absoluteFile

    @Test fun sendsOnlyTheTitleToTheFixedScript() = runBlocking {
        val tool = tool { argv, timeout ->
            assertEquals(listOf("python3", script.absolutePath), argv.take(2))
            assertEquals(3, argv.size)
            assertEquals("{\"title\":\" Weekly \\\"review\\\" \"}", argv[2])
            assertEquals(5_000L, timeout)
            result("""{"ok":true,"operation":{"kind":"create_event","title":"Weekly \"review\""}}""")
        }
        assertEquals("Weekly \"review\"", tool.proposeTitle(" Weekly \"review\" "))
    }

    @Test fun rejectsOutputThatDoesNotDescribeTheRequestedOperation() = runBlocking {
        for (output in listOf(
            "not JSON",
            """{"ok":"true","operation":{"kind":"create_event","title":"Review"}}""",
            """{"ok":true,"operation":{"kind":"delete_items","title":"Review"}}""",
            """{"ok":true,"operation":{"kind":"create_event","title":"Different"}}""",
            """{"ok":true,"operation":{"kind":"create_event","title":"Review","transaction_id":"other"}}""",
            """{"ok":true,"operation":{"kind":"create_event","title":"Review"}} trailing"""
        )) assertRejected(tool { _, _ -> result(output) })
    }

    @Test fun rejectsRunnerFailuresWithoutExposingDiagnostics() = runBlocking {
        for (failure in listOf(PythonResult.Unavailable, PythonResult.TimedOut,
            PythonResult.OutputLimitExceeded, PythonResult.Completed(1, "private", "private"))) {
            assertRejected(tool { _, _ -> failure })
        }
    }

    @Test fun validatesRenameAgainstTheExactRequestedIdAndTitle() = runBlocking {
        val id = Long.MAX_VALUE
        val valid = """{"ok":true,"operation":{"kind":"rename_event","event_id":$id,"title":"Review"}}"""
        val accepting = tool { argv, _ ->
            val request = JSONObject(argv[2])
            assertEquals(2, request.length())
            assertEquals(id, request.getLong("event_id"))
            assertEquals(" Review ", request.getString("title"))
            result(valid)
        }
        assertEquals("Review", accepting.proposeRename(id, " Review "))

        for (output in listOf(valid.replace("$id", "${id - 1}"),
            valid.replace("$id", "\"$id\""), valid.replace("Review", "Wrong"),
            valid.replace("rename_event", "create_event"))) {
            try {
                tool { _, _ -> result(output) }.proposeRename(id, "Review")
                fail("Expected the rename to be rejected")
            } catch (failure: AgentLoopFailure) {
                assertEquals("Python rename-event proposal failed", failure.message)
            }
        }
    }

    @Test fun groupingRequiresExactTypedArgumentsInTheReply() = runBlocking {
        val ref = "123e4567-e89b-12d3-a456-426614174000:1"
        for ((kind, fields) in listOf(
            "attach_item" to mapOf("item_id" to 3L, "event_id" to 7L),
            "attach_item" to mapOf("item_id" to 3L, "event_ref" to ref),
            "detach_item" to mapOf("item_id" to 3L)
        )) {
            val response = JSONObject().put("ok", true)
                .put("operation", JSONObject(fields).put("kind", kind))
            tool { argv, _ ->
                val request = JSONObject(argv.last())
                assertEquals(fields.size, request.length())
                for ((key, value) in fields) assertEquals(value.toString(), request.get(key).toString())
                result(response.toString())
            }.validateGrouping(kind, fields)

            for (wrongId in listOf("3", 4, 3.5)) {
                response.getJSONObject("operation").put("item_id", wrongId)
                try {
                    tool { _, _ -> result(response.toString()) }.validateGrouping(kind, fields)
                    fail("Expected the grouping operation to be rejected")
                } catch (failure: AgentLoopFailure) {
                    assertEquals("Python ${kind.replace('_', '-')} proposal failed", failure.message)
                }
            }
        }
    }

    @Test fun splitRequiresTheExactEventIdAndOperation() = runBlocking {
        val valid = """{"ok":true,"operation":{"kind":"split_event","event_id":9}}"""
        tool { argv, _ ->
            val request = JSONObject(argv.last())
            assertEquals(1, request.length())
            assertEquals(9, request.get("event_id"))
            result(valid)
        }.validateSplit(9)
        for (output in listOf(valid.replace(":9", ":10"), valid.replace(":9", ":\"9\""),
            valid.replace("split_event", "rename_event"))) {
            try {
                tool { _, _ -> result(output) }.validateSplit(9)
                fail("Expected the split to be rejected")
            } catch (failure: AgentLoopFailure) {
                assertEquals("Python split-event proposal failed", failure.message)
            }
        }
    }

    @Test fun deleteRequiresTheSameOrderedIntegerIds() = runBlocking {
        val ids = listOf(7L, Long.MAX_VALUE)
        fun reply(values: String) = """{"ok":true,"operation":{"kind":"delete_items","ids":$values}}"""
        tool { argv, _ ->
            assertEquals("""{"ids":[7,${Long.MAX_VALUE}]}""", argv.last())
            result(reply("[7,${Long.MAX_VALUE}]"))
        }.validateDelete(ids)
        for (values in listOf("[${Long.MAX_VALUE},7]", "[8,${Long.MAX_VALUE}]", "[7]",
            "[7,${Long.MAX_VALUE},9]", "[\"7\",${Long.MAX_VALUE}]", "[7.0,${Long.MAX_VALUE}]")) {
            try {
                tool { _, _ -> result(reply(values)) }.validateDelete(ids)
                fail("Expected changed IDs to be rejected: $values")
            } catch (failure: AgentLoopFailure) {
                assertEquals("Python delete-items proposal failed", failure.message)
            }
        }
    }

    @Test fun mergeRequiresExactKindTitleAndOrderedIds() = runBlocking {
        val ids = listOf(9L, 2L)
        for (kind in listOf("merge_events", "merge_items")) {
            val valid = """{"ok":true,"operation":{"kind":"$kind","ids":[9,2],"title":"Review"}}"""
            tool { argv, _ ->
                val request = JSONObject(argv.last())
                assertEquals(3, request.length())
                assertEquals(kind, request.getString("kind"))
                assertEquals("[9,2]", request.getJSONArray("ids").toString())
                assertEquals("Review", request.getString("title"))
                result(valid)
            }.validateMerge(kind, ids, "Review")
            val other = if (kind == "merge_events") "merge_items" else "merge_events"
            for (output in listOf(valid.replace(kind, other), valid.replace("Review", "Changed"),
                valid.replace("[9,2]", "[2,9]"), valid.replace("[9,2]", "[9,2.0]"))) {
                try {
                    tool { _, _ -> result(output) }.validateMerge(kind, ids, "Review")
                    fail("Expected altered merge proposal to be rejected")
                } catch (failure: AgentLoopFailure) {
                    assertEquals("Python ${kind.replace('_', '-')} proposal failed", failure.message)
                }
            }
        }
    }

    private suspend fun assertRejected(tool: PythonCreateEventTool) {
        try {
            tool.proposeTitle("Review")
            fail("Expected the operation to be rejected")
        } catch (failure: AgentLoopFailure) {
            assertEquals("Python create-event proposal failed", failure.message)
        }
    }

    private fun tool(run: suspend (List<String>, Long) -> PythonResult) =
        PythonCreateEventTool(script, object : PythonRunner {
            override suspend fun run(argv: List<String>, timeoutMs: Long) = run(argv, timeoutMs)
        })

    private fun result(stdout: String) = PythonResult.Completed(0, stdout, "")
}
