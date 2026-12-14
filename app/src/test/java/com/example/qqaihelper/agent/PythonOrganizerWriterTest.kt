package com.example.qqaihelper.agent

import java.io.File
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
@org.robolectric.annotation.Config(sdk = [35])
class PythonOrganizerWriterTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun usesFixedScriptAndPrivateRequestFileAndCleansUp() = runBlocking {
        val script = folder.newFile("organize_commit.py")
        val database = folder.newFile("schedule.db")
        val requests = folder.newFolder("requests")
        val payload = JSONObject().put("token", "fixture-secret")
        val writer = PythonOrganizerWriter(script, requests, object : PythonRunner {
            override suspend fun run(argv: List<String>, timeoutMs: Long): PythonResult {
                assertEquals(listOf("python3", script.absolutePath, database.absolutePath), argv.take(3))
                assertEquals(4, argv.size)
                assertEquals(5_000L, timeoutMs)
                assertFalse(argv.any { it.contains("fixture-secret") })
                val request = File(argv.last())
                assertEquals(requests.canonicalFile, request.canonicalFile.parentFile)
                assertEquals(payload.toString(), request.readText())
                return PythonResult.Completed(0, "{\"item_ids\":[1,2147483648]}", "")
            }
        })
        assertEquals(setOf(1L, 2147483648L), writer.execute(database, payload))
        assertEquals(0, requests.listFiles()!!.size)
    }

    @Test fun refusesInvalidRepliesAndCleansUp() {
        val requests = folder.newFolder("requests")
        for (result in listOf(
            PythonResult.Unavailable,
            PythonResult.TimedOut,
            PythonResult.OutputLimitExceeded,
            PythonResult.Completed(1, "{\"item_ids\":[]}", "private diagnostic"),
            PythonResult.Completed(0, "{\"item_ids\":[1.0]}", ""),
            PythonResult.Completed(0, "{\"item_ids\":[1,1]}", ""),
            PythonResult.Completed(0, "{\"item_ids\":[]}{}", "")
        )) {
            val writer = PythonOrganizerWriter(File(folder.root, "organize_undo.py"), requests, object : PythonRunner {
                override suspend fun run(argv: List<String>, timeoutMs: Long): PythonResult = result
            })
            val failure = assertThrows(AgentLoopFailure::class.java) {
                runBlocking { writer.execute(File(folder.root, "schedule.db"), JSONObject()) }
            }
            val expected = when (result) {
                PythonResult.Unavailable -> " (unavailable)"
                PythonResult.TimedOut -> " (timeout)"
                PythonResult.OutputLimitExceeded -> " (output limit)"
                is PythonResult.Completed -> if (result.exitCode == 0) "" else " (exit 1)"
            }
            assertEquals("Python organizer writer failed$expected", failure.message)
            assertEquals(0, requests.listFiles()!!.size)
        }
    }

    @Test fun recognizesExactStaleReply() = runBlocking {
        val writer = PythonOrganizerWriter(File(folder.root, "organize_undo.py"), folder.newFolder(), object : PythonRunner {
            override suspend fun run(argv: List<String>, timeoutMs: Long): PythonResult =
                PythonResult.Completed(0, "{\"item_ids\":null}\n", "")
        })
        assertNull(writer.execute(File(folder.root, "schedule.db"), JSONObject()))
    }
}
