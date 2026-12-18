package com.example.qqaihelper.agent

import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PythonBeginTransactionTest {
    private val script = File("organize_begin_transaction.py").absoluteFile
    private val rollbackScript = File("organize_rollback_transaction.py").absoluteFile
    private val database = File("schedule.db").absoluteFile
    private val request = ChangeTransactionStore.BeginRequest(
        "d319c316-a1f7-4df4-a082-8863702de371",
        "415083ad-825b-44e7-85f9-8d07950cdf6f",
        "2026-12-07T08:00:00.000Z"
    )
    private val transactionId get() = request.transactionId
    private val lifecycleId get() = request.lifecycleId
    private val timestamp get() = request.createdAt

    @Test fun invokesOnlyTheFixedScriptWithAppOwnedDatabaseAndTransactionMetadata() = runBlocking {
        val adapter = adapter { argv, timeout ->
            assertEquals(listOf("python3", script.absolutePath), argv.take(2))
            assertEquals(6, argv.size)
            assertEquals(database.absolutePath, argv[2])
            assertEquals(transactionId, argv[3])
            assertEquals(lifecycleId, argv[4])
            assertEquals(timestamp, argv[5])
            assertEquals(5_000L, timeout)
            PythonResult.Completed(0, """{"transaction_id":"$transactionId"}""", "")
        }
        assertEquals(transactionId, adapter.begin(database, request))
    }

    @Test fun rollbackUsesOnlyFixedScriptAndValidatesTheResult() = runBlocking {
        val adapter = adapter { argv, timeout ->
            assertEquals(listOf("python3", rollbackScript.absolutePath), argv.take(2))
            assertEquals(listOf(database.absolutePath, transactionId, lifecycleId, timestamp), argv.drop(2))
            assertEquals(5_000L, timeout)
            PythonResult.Completed(0, """{"rolled_back":true}""", "")
        }
        assertEquals(true, adapter.rollback(database, transactionId, lifecycleId, timestamp))
    }

    @Test fun rejectsInvalidLifecycleBeforeRunningRollback() = runBlocking {
        var invoked = false
        val result = runCatching { adapter { _, _ -> invoked = true; PythonResult.Completed(0, """{"rolled_back":true}""", "") }.rollback(database, transactionId, "not-a-uuid", timestamp) }
        assertEquals(AgentLoopFailure::class.java, result.exceptionOrNull()?.javaClass)
        assertEquals(false, invoked)
    }

    @Test fun rejectsMalformedRollbackResults() = runBlocking {
        for (output in listOf("not json", """{"rolled_back":"true"}""", """{"rolled_back":false,"extra":1}""", """{"rolled_back":true} trailing""")) {
            try {
                adapter { _, _ -> PythonResult.Completed(0, output, "") }
                    .rollback(database, transactionId, lifecycleId, timestamp)
                fail("Expected malformed rollback result rejection")
            } catch (_: AgentLoopFailure) { }
        }
    }

    @Test fun rejectsRepliesForADifferentTransaction() = runBlocking {
        val adapter = adapter { _, _ ->
            PythonResult.Completed(0, """{"transaction_id":"$lifecycleId"}""", "")
        }
        try {
            adapter.begin(database, request)
            fail("Expected transaction mismatch rejection")
        } catch (_: AgentLoopFailure) { }
    }

    @Test fun rejectsUnavailableTimedOutOrMalformedPythonReplies() = runBlocking {
        for (result in listOf(
            PythonResult.Unavailable,
            PythonResult.TimedOut,
            PythonResult.OutputLimitExceeded,
            PythonResult.Completed(1, "private", "private"),
            PythonResult.Completed(0, "not json", ""),
            PythonResult.Completed(0, """{"transaction_id":"$transactionId","extra":true}""", ""),
            PythonResult.Completed(0, """{"transaction_id":"$transactionId"} trailing""", "")
        )) {
            try {
                adapter { _, _ -> result }.begin(database, request)
                fail("Expected invalid Python result rejection: $result")
            } catch (_: AgentLoopFailure) { }
        }
    }

    @Test fun stageUsesFixedScriptAndRequiresExactIntegerSequence() = runBlocking {
        val stageScript = File("organize_stage_operation.py").absoluteFile
        val payload = """{"kind":"CreateEvent","title":"亲子活动","createdAt":"$timestamp"}"""
        for (output in listOf("""{"seq":2}""", """{"seq":"2"}""", """{"seq":2.0}""", """{"seq":1}""", """{"seq":2} trailing""")) {
            val stage = PythonStageOperation(stageScript, PythonRunner { argv, timeout ->
                assertEquals(listOf("python3", stageScript.absolutePath, database.absolutePath, transactionId,
                    lifecycleId, "2", payload), argv)
                assertEquals(5_000L, timeout)
                PythonResult.Completed(0, output, "")
            })
            val result = runCatching { stage.append(database, transactionId, lifecycleId, 2, payload) }
            if (output == """{"seq":2}""") result.getOrThrow()
            else assertEquals(AgentLoopFailure::class.java, result.exceptionOrNull()?.javaClass)
        }
    }

    private fun adapter(block: suspend (List<String>, Long) -> PythonResult): PythonBeginTransaction =
        PythonBeginTransaction(script, rollbackScript, PythonRunner(block))

    private fun PythonRunner(block: suspend (List<String>, Long) -> PythonResult): PythonRunner =
        object : PythonRunner { override suspend fun run(argv: List<String>, timeoutMs: Long) = block(argv, timeoutMs) }
}
