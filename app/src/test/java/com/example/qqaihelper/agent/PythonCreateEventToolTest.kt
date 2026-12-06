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
