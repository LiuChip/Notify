package com.example.qqaihelper.agent

import com.example.qqaihelper.ai.LlmClient
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Delay
import kotlinx.coroutines.DisposableHandle
import kotlinx.coroutines.InternalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.coroutines.CoroutineContext

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AgentLoopTest {
    @Test fun requiredContextReachesFirstModelRequestEvenIfModelNeverCallsReadTool() = runBlocking {
        val h = Harness()
        val model = Model(listOf(FINAL))
        val rows = org.json.JSONArray((1..83).map { JSONObject().put("id", it) })
        var reads = 0
        val loop = h.loop(model, preflightContext = {
            reads++
            JSONObject().put("items", rows)
        })
        val counts = mutableListOf<Int>()
        assertEquals(TID, loop.propose("organize", onRead = counts::add))
        assertEquals(listOf(83), counts)
        assertEquals(1, reads)
        val sent = JSONObject(model.requests.single()).getJSONArray("effective_items")
        assertEquals((1..83).toList(), (0 until sent.length()).map { sent.getJSONObject(it).getInt("id") })
        assertTrue(h.calls.isEmpty())
    }

    @Test fun changesDuringReadAndBeforeDispatchCoalesceIntoOneFreshRequest() = runBlocking {
        val h = Harness()
        var version = 1L
        val model = Model(listOf(FINAL))
        val loop = h.loop(model, scheduleVersion = { version }, preflightContext = {
            itemsAt(version).also { if (version == 1L) version = 2L }
        })
        loop.propose("group by course", onProgress = { if (version == 2L) version = 4L })
        assertEquals(listOf(TID), h.discarded)
        assertEquals(2, h.begins)
        assertFreshSnapshot(model.requests.single(), 4L)
    }

    @Test fun changeDuringLastResponseRestartsWithoutOldObservationsOrStagedIds() = runBlocking {
        val h = Harness()
        var version = 1L
        var calls = 0
        val model = Model(listOf(CALL, FINAL, FINAL)) { if (++calls == 2) version = 3L }
        val loop = h.loop(model, scheduleVersion = { version }, preflightContext = { itemsAt(version) })
        assertEquals("$TID-2", loop.propose("group by course"))
        assertFalse(JSONObject(model.requests.first()).has("schedule_update"))
        assertTrue(model.requests[1].contains("calendar observation"))
        assertFreshSnapshot(model.requests[2], 3L)
        assertEquals(listOf(TID), h.discarded)
        assertEquals(RunStatus.PREVIEW, h.state.state.value.status)
    }

    @Test fun staleResponseCannotDispatchToolAndStalePublishCannotEnterPreview() = runBlocking {
        val h = Harness()
        var version = 1L
        val model = Model(listOf(CALL, FINAL, FINAL)) { if (version == 1L) version++ }
        val loop = h.loop(model, scheduleVersion = { version }, preflightContext = { itemsAt(version) },
            publishPreview = { _, observed, publish ->
                assertEquals(RunStatus.PROPOSING, h.state.state.value.status)
                if (observed == 2L) version++
                observed == version && publish().also { version++ }
            })
        assertEquals("$TID-3", loop.propose("group by course"))
        assertTrue(h.calls.isEmpty())
        assertEquals(listOf(TID, "$TID-2"), h.discarded)
        assertFreshSnapshot(model.requests.last(), 3L)
        assertEquals(3, model.requests.size)
        assertEquals(4L, version)
        assertEquals(RunStatus.PREVIEW, h.state.state.value.status)
    }

    @Test fun targetDeletedWhileToolReadsRestartsAgainstNewContext() = runBlocking {
        var version = 1L
        val h = Harness(dispatch = { version++; error("missing old item") })
        val model = Model(listOf(CALL, FINAL))
        h.loop(model, scheduleVersion = { version }, preflightContext = { itemsAt(version) })
            .propose("group by course")
        assertEquals(listOf(TID), h.discarded)
        assertFreshSnapshot(model.requests.last(), 2L)
    }

    @Test fun repeatedChangesExhaustBoundedRestartsAndDiscardAllAttempts() = runBlocking {
        var version = 1L
        val h = Harness()
        val model = Model(List(5) { FINAL }) { version++ }
        expectFailure<AgentLoopFailure> {
            h.loop(model, scheduleVersion = { version }).propose("group by course")
        }
        assertEquals(4, model.requests.size)
        assertEquals(4, h.discarded.distinct().size)
        assertEquals(RunStatus.FAILED, h.state.state.value.status)
    }

    @Test fun cancellationInsidePublicationGuardCannotPublishOrRestart() = runBlocking {
        val h = Harness()
        val model = Model(listOf(FINAL))
        val worker = launch {
            val loop = h.loop(model, scheduleVersion = { 1L }, publishPreview = { _, _, publish ->
                coroutineContext[kotlinx.coroutines.Job]!!.cancel()
                publish()
            })
            loop.propose("group by course")
        }
        worker.join()
        assertTrue(worker.isCancelled)
        assertEquals(listOf(TID), h.discarded)
        assertEquals(1, model.requests.size)
        assertEquals(RunStatus.ROLLED_BACK, h.state.state.value.status)
    }

    private fun itemsAt(version: Long) =
        JSONObject().put("items", org.json.JSONArray().put(JSONObject().put("id", version)))

    private fun assertFreshSnapshot(serialized: String, version: Long) {
        val request = JSONObject(serialized)
        assertEquals("group by course", request.getString("request"))
        assertEquals("日程已经更新", request.getString("schedule_update"))
        assertEquals(itemsAt(version).getJSONArray("items").toString(), request.getJSONArray("effective_items").toString())
        assertEquals(0, request.getJSONArray("observations").length())
    }

    @Test fun oversizedSerializedContextFailsBeforeModelOrToolWritesAndReportsOnlyMetrics() = runBlocking {
        val secret = "私密日程 \"标题\" \\ 不应出现在错误中"
        val rows = org.json.JSONArray().put(JSONObject().put("title", secret))
        val readContext: suspend () -> JSONObject = { JSONObject().put("items", rows) }
        val probe = Model(listOf(FINAL))
        Harness().loop(probe, preflightContext = readContext).propose("organize")
        val fullBytes = probe.promptBytes(0)
        val ceiling = fullBytes - 1

        val control = Harness().loop(Model(listOf(FINAL)), preflightContext = {
            JSONObject().put("items", org.json.JSONArray())
        }, maxRequestBytes = ceiling)
        assertEquals(TID, control.propose("organize"))
        assertEquals(TID, Harness().loop(Model(listOf(FINAL)), preflightContext = readContext,
            maxRequestBytes = fullBytes).propose("organize"))

        val h = Harness()
        val model = Model(listOf(CALL))
        val loop = h.loop(model, preflightContext = readContext, maxRequestBytes = ceiling)
        val failure = expectFailure<AgentLoopFailure> { loop.propose("organize") }

        assertTrue(model.requests.isEmpty())
        assertTrue(h.calls.isEmpty())
        assertEquals(0, h.begins)
        assertTrue(h.state.state.value.message.contains("rows"))
        assertTrue(h.state.state.value.message.contains("bytes"))
        assertTrue(h.discarded.isEmpty())
        assertTrue(failure.message!!.contains("1 rows"))
        assertTrue(failure.message!!.contains("$fullBytes bytes"))
        assertFalse(failure.message!!.contains(secret))
        assertFalse(h.state.state.value.message.contains(secret))
    }

    @Test fun accumulatedObservationsOverBudgetDiscardStagingBeforeNextModelCall() = runBlocking {
        val replies = listOf(CALL, CALL, FINAL)
        val probe = Model(replies)
        Harness().loop(probe).propose("organize")
        val secondRoundBytes = probe.promptBytes(1)
        val thirdRoundBytes = probe.promptBytes(2)
        assertTrue(probe.promptBytes(0) < secondRoundBytes)
        assertTrue(secondRoundBytes < thirdRoundBytes)

        val h = Harness()
        val model = Model(replies)
        val failure = expectFailure<AgentLoopFailure> {
            h.loop(model, maxRequestBytes = secondRoundBytes).propose("organize")
        }

        assertEquals(probe.requests.take(2), model.requests)
        assertEquals(listOf(TID to "list_items", TID to "list_items"), h.calls)
        assertEquals(1, h.begins)
        assertEquals(listOf(TID), h.discarded)
        assertEquals(RunStatus.FAILED, h.state.state.value.status)
        assertTrue(failure.message.orEmpty().contains("$thirdRoundBytes bytes"))
        assertEquals(failure.message, h.state.state.value.message)
        assertFalse(h.state.state.value.message.contains("calendar observation"))
    }

    @Test fun requiredContextFailurePreventsStagingAndModelRequest() = runBlocking {
        val h = Harness()
        val model = Model(listOf(FINAL))
        expectFailure<IllegalStateException> {
            h.loop(model, preflightContext = { error("Read failed") }).propose("organize")
        }
        assertTrue(model.requests.isEmpty())
        assertEquals(0, h.begins)
        assertTrue(h.discarded.isEmpty())
    }
    @Test fun feedsToolObservationsBackAndReturnsTrustedPreviewId() = runBlocking {
        val h = Harness()
        val model = Model(listOf(CALL, FINAL))
        val progress = mutableListOf<RunProgress>()
        assertEquals(TID, h.loop(model).propose("private calendar input", progress::add))
        assertEquals(listOf(TID to "list_items"), h.calls)
        assertTrue(model.requests[1].contains("calendar observation"))
        assertTrue(model.requests[0].contains("private calendar input"))
        assertFalse(progress.any { "private calendar input" in it.message || "calendar observation" in it.message })
        assertEquals(RunStatus.PREVIEW, h.state.state.value.status)
        assertTrue(h.discarded.isEmpty())
    }

    @Test fun stopsBeforeFourthRoundAfterThreeToolLessResponses() = runBlocking {
        val h = Harness()
        val model = Model(listOf("continue", "still planning", "almost done", CALL, FINAL))
        expectFailure<AgentLoopFailure> { h.loop(model).propose("organize") }
        assertEquals(3, model.requests.size)
        assertTrue(h.calls.isEmpty())
        assertEquals(listOf(TID), h.discarded)
        assertEquals(RunStatus.ROLLED_BACK, h.state.state.value.status)
    }

    @Test fun progressingToolsResetStallCounterAndAllowMoreThanTwentyRounds() = runBlocking {
        val h = Harness()
        val model = Model(List(21) { listOf("plan", "continue", CALL) }.flatten() + FINAL)
        assertEquals(TID, h.loop(model).propose("organize"))
        assertEquals(21, h.calls.size)
        assertEquals(64, h.state.state.value.round)
    }

    @Test fun firstContentDeadlineDoesNotLimitToolExecutionAfterModelReply() = runBlocking {
        val clock = VirtualDeadlines()
        val h = Harness(dispatch = { awaitCancellation() })
        val model = Model(listOf(CALL)) { clock.elapseBy(30_000) }
        val job = launch(clock, start = CoroutineStart.UNDISPATCHED) {
            h.loop(model).propose("organize")
        }
        assertEquals(30_000L, clock.now)
        assertEquals(listOf(120_000L), model.budgets)
        clock.elapseBy(120_000)
        assertTrue("the first-content deadline must not wrap tool execution", job.isActive)
        assertTrue(h.discarded.isEmpty())
        job.cancelAndJoin()
        assertTrue(job.isCancelled)
        assertEquals(listOf(TID), h.discarded)
        assertEquals(RunStatus.ROLLED_BACK, h.state.state.value.status)
    }

    @Test fun cancellationDiscardsStagingAndPropagates() = runBlocking {
        val h = Harness()
        val model = Model(listOf(FINAL)) { awaitCancellation() }
        val job = launch(start = CoroutineStart.UNDISPATCHED) { h.loop(model).propose("organize") }
        job.cancelAndJoin()
        assertTrue(job.isCancelled)
        assertEquals(listOf(TID), h.discarded)
        assertEquals(RunStatus.ROLLED_BACK, h.state.state.value.status)
    }

    @Test fun nextProposalWaitsForCancelledProposalToFinishDiscarding() =
        assertCleanupPrecedesNextProposal(separateLoops = false)

    @Test fun distinctLoopsSharingDependenciesWaitForCancelledProposalCleanup() =
        assertCleanupPrecedesNextProposal(separateLoops = true)

    private fun assertCleanupPrecedesNextProposal(separateLoops: Boolean) = runBlocking {
        val state = RunStateStore()
        val events = mutableListOf<String>()
        val discardStarted = CompletableDeferred<Unit>()
        val releaseDiscard = CompletableDeferred<Unit>()
        var begun = 0
        var modelCalls = 0
        val model = object : LlmClient {
            override suspend fun complete(system: String, user: String, timeoutMs: Long): String {
                if (++modelCalls == 1) awaitCancellation()
                return FINAL
            }
        }
        val catalog = ToolCatalog(emptyList(), DefaultAgentPermission())
        val lifecycle = object : ProposalLifecycle {
            override suspend fun begin(): String = "tid-${++begun}".also { events += "begin $it" }
            override suspend fun discard(transactionId: String) {
                discardStarted.complete(Unit)
                releaseDiscard.await()
                events += "discard $transactionId"
            }
        }
        val dispatcher = ProposalToolDispatcher { _, _, _ -> error("No tools expected") }
        val firstLoop = AgentLoop(model, catalog, state, lifecycle, dispatcher)
        val secondLoop = if (separateLoops) AgentLoop(model, catalog, state, lifecycle, dispatcher) else firstLoop
        val first = launch(start = CoroutineStart.UNDISPATCHED) { firstLoop.propose("first") }
        val second = async(start = CoroutineStart.UNDISPATCHED) { secondLoop.propose("second") }
        try {
            first.cancel()
            discardStarted.await()
            assertEquals(listOf("begin tid-1"), events)
            assertEquals(1L, state.state.value.runId)
        } finally {
            releaseDiscard.complete(Unit)
        }
        first.join()
        assertEquals("tid-2", second.await())
        assertEquals(listOf("begin tid-1", "discard tid-1", "begin tid-2"), events)
        assertEquals(RunStatus.PREVIEW, state.state.value.status)
    }

    @Test fun malformedProtocolFailsInFirstRoundWithoutDispatch() = runBlocking {
        val malformed = listOf(
            """{'tool':'list_items','args':{}}""",
            """{"tool":"list_items","args":{},}""",
            """[{"tool":"list_items","args":{}}]""",
            """{"tool":"list_items","tool":"list_items","args":{}}""",
            """{"tool":"list_items","args":{}} {"final":"preview-ready"}"""
        )
        for (response in malformed) {
            val h = Harness()
            val model = Model(listOf(response, FINAL))
            expectFailure<AgentLoopFailure> { h.loop(model).propose("organize") }
            assertEquals(1, model.requests.size)
            assertTrue(h.calls.isEmpty())
            assertEquals(listOf(TID), h.discarded)
            assertEquals(RunStatus.FAILED, h.state.state.value.status)
        }
    }

    @Test fun toolFailureDiscardsStagingWithoutLeakingFailureTextInRunState() = runBlocking {
        val h = Harness(dispatch = { error("private tool failure details") })
        expectFailure<IllegalStateException> { h.loop(Model(listOf(CALL))).propose("organize") }
        assertEquals(listOf(TID), h.discarded)
        assertEquals(RunStatus.FAILED, h.state.state.value.status)
        assertFalse(h.state.state.value.message.contains("private tool failure details"))
    }

    @Test fun privilegedOrUnknownToolsCannotReachDispatcherOrAppearInToolMetadata() = runBlocking {
        for (name in listOf("commit_transaction", "rollback_transaction", "begin_transaction", "python")) {
            val h = Harness()
            val model = Model(listOf("""{"tool":"$name","args":{}}"""))
            expectFailure<AgentPermissionDenied> { h.loop(model).propose("organize") }
            assertTrue(model.systems.single().contains("list_items"))
            assertFalse(model.systems.single().contains(name))
            assertTrue(h.calls.isEmpty())
            assertEquals(listOf(TID), h.discarded)
        }
    }

    @Test fun rejectsModelSuppliedTransactionId() = runBlocking {
        val h = Harness()
        val model = Model(listOf("""{"tool":"list_items","args":{"transaction_id":"someone-elses-tid"}}"""))
        expectFailure<AgentLoopFailure> { h.loop(model).propose("organize") }
        assertTrue(h.calls.isEmpty())
        assertEquals(listOf(TID), h.discarded)
    }

    @Test fun termuxRunnerReportsUnavailableInsteadOfPretendingToExecute() = runBlocking {
        assertEquals(PythonResult.Unavailable, TermuxPythonRunner().run(listOf("python3", "tool.py"), 1_000))
    }

    private class Harness(private val dispatch: suspend () -> Unit = {}) {
        val state = RunStateStore()
        val calls = mutableListOf<Pair<String, String>>()
        val discarded = mutableListOf<String>()
        var begins = 0
        private val catalog = ToolCatalog(listOf("list_items", "begin_transaction", "commit_transaction", "rollback_transaction").map { tool ->
            object : AgentTool {
                override val name = tool
                override val arguments = "{}"
                override val description = "Schedule tool"
                override suspend fun execute(args: JSONObject) = JSONObject().put("items", "calendar observation")
            }
        }, DefaultAgentPermission())

        fun loop(
            model: LlmClient,
            preflightContext: (suspend () -> JSONObject)? = null,
            maxRequestBytes: Int = 1_048_576,
            scheduleVersion: (() -> Long)? = null,
            publishPreview: ((String, Long, () -> Boolean) -> Boolean)? = null
        ): AgentLoop = AgentLoop(model, catalog, state, object : ProposalLifecycle {
            override suspend fun begin(): String = if (++begins == 1) TID else "$TID-$begins"
            override suspend fun discard(transactionId: String) { discarded += transactionId }
        }, ProposalToolDispatcher { tid, tool, args ->
            calls += tid to tool
            dispatch()
            catalog.dispatch(tool, args)
        }, preflightContext = preflightContext, maxRequestBytes = maxRequestBytes,
            scheduleVersion = scheduleVersion, publishPreview = publishPreview)
    }

    private class Model(replies: List<String>, private val beforeReply: suspend () -> Unit = {}) : LlmClient {
        private val script = replies.iterator()
        val systems = mutableListOf<String>()
        val requests = mutableListOf<String>()
        val budgets = mutableListOf<Long>()

        fun promptBytes(roundIndex: Int): Int = systems[roundIndex].toByteArray(Charsets.UTF_8).size +
            requests[roundIndex].toByteArray(Charsets.UTF_8).size

        override suspend fun complete(system: String, user: String, timeoutMs: Long): String {
            systems += system
            requests += user
            budgets += timeoutMs
            beforeReply()
            return script.next()
        }
    }

    // The module does not depend on coroutines-test. Drive withTimeout's Delay clock directly.
    @OptIn(InternalCoroutinesApi::class)
    private class VirtualDeadlines : CoroutineDispatcher(), Delay {
        private data class Deadline(val time: Long, val callback: Runnable)
        private val deadlines = mutableListOf<Deadline>()
        var now = 0L
            private set

        override fun isDispatchNeeded(context: CoroutineContext) = false
        override fun dispatch(context: CoroutineContext, block: Runnable) = block.run()
        override fun scheduleResumeAfterDelay(timeMillis: Long, continuation: kotlinx.coroutines.CancellableContinuation<Unit>) =
            error("Only withTimeout deadlines are expected")

        override fun invokeOnTimeout(timeMillis: Long, block: Runnable, context: CoroutineContext): DisposableHandle {
            val deadline = Deadline(now + timeMillis, block)
            deadlines += deadline
            return DisposableHandle { deadlines.remove(deadline) }
        }

        fun elapseBy(millis: Long) {
            val end = now + millis
            while (true) {
                val next = deadlines.filter { it.time <= end }.minByOrNull { it.time } ?: break
                deadlines.remove(next)
                now = next.time
                next.callback.run()
            }
            now = end
        }
    }

    private suspend inline fun <reified T : Throwable> expectFailure(block: () -> Unit): T {
        try { block() } catch (e: Throwable) {
            if (e is T) return e
            throw e
        }
        throw AssertionError("Expected ${T::class.simpleName}")
    }

    companion object {
        private const val TID = "trusted-tid"
        private const val CALL = """{"tool":"list_items","args":{"event_id":1}}"""
        private const val FINAL = """{"final":"preview-ready"}"""
    }
}
