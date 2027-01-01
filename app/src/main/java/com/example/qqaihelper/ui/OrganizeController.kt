package com.example.qqaihelper.ui

import com.example.qqaihelper.agent.AgentLoop
import com.example.qqaihelper.agent.ApplyResult
import com.example.qqaihelper.agent.Change
import com.example.qqaihelper.agent.ChangeTransactionStore
import com.example.qqaihelper.agent.SelectionConflict
import com.example.qqaihelper.agent.DefaultAgentPermission
import com.example.qqaihelper.agent.ProposalLifecycle
import com.example.qqaihelper.agent.PythonCreateEventTool
import com.example.qqaihelper.agent.PythonEventReader
import com.example.qqaihelper.agent.PythonItemReader
import com.example.qqaihelper.agent.PythonStageOperation
import com.example.qqaihelper.agent.PythonBeginTransaction
import com.example.qqaihelper.agent.PythonOrganizerWriter
import org.json.JSONObject
import com.example.qqaihelper.agent.RunPhase
import com.example.qqaihelper.agent.RunStateStore
import com.example.qqaihelper.ai.LlmClient
import com.example.qqaihelper.ai.ModelProvider
import com.example.qqaihelper.data.AppGraph
import com.example.qqaihelper.data.ScheduleRevision
import androidx.work.await
import com.example.qqaihelper.reminder.ReminderRecoveryWorker
import com.example.qqaihelper.reminder.recoverOrganizerReminders
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** UI-only workflow. A model tool can stage changes but cannot receive a review or authorize apply. */
internal class OrganizeController(
    private val graph: AppGraph,
    private val model: LlmClient?,
    private val vault: OrganizeUndoVault,
    pythonCreateEvent: PythonCreateEventTool? = null,
    pythonEventReader: PythonEventReader? = null,
    pythonItemReader: PythonItemReader? = null,
    loadPythonTools: () -> PythonTools? = { null },
    private val loadWriters: () -> Writers? = { null },
    private val loadTransactions: suspend () -> PythonBeginTransaction? = { graph.loadOrganizerTransactions() }
) {
    internal data class PythonTools(
        val mutations: PythonCreateEventTool,
        val events: PythonEventReader,
        val items: PythonItemReader,
        val stage: PythonStageOperation
    )
    internal data class Writers(val commit: PythonOrganizerWriter, val undo: PythonOrganizerWriter)
    private val writers by lazy(loadWriters)
    private var transactionTools: PythonBeginTransaction? = null
    private val store = graph.changeTransactions
    private val permission = DefaultAgentPermission()
    private val runState = RunStateStore()
    private val operationLock = Mutex()
    private val tools by lazy {
        val packaged = loadPythonTools()
        OrganizeProposalTools(
            graph, permission,
            packaged?.mutations ?: pythonCreateEvent,
            packaged?.events ?: pythonEventReader,
            packaged?.items ?: pythonItemReader,
            packaged?.stage
        )
    }
    private fun newLoop(
        choice: ConversationModels.Choice?,
        published: (ChangeTransactionStore.Preview) -> Unit
    ): AgentLoop {
        check(choice == null || (!choice.unavailable && (choice.model != null || choice.local)))
        // Resolve the provider once, even when a calendar write causes another round.
        val bound = model ?: ModelProvider.from(graph.appContextValue, "organizer", graph.modelUsageReporter(),
            selected = choice?.model, requireLocal = choice?.local == true)
        return AgentLoop(bound, tools.catalog, runState, object : ProposalLifecycle {
            override suspend fun begin(): String {
                val transactions = transactionTools ?: loadTransactions().also { transactionTools = it }
                val request = store.newBeginRequest(graph.isoNow())
                if (transactions == null) {
                    val id = store.begin(request)
                    tools.begin(id)
                    return id
                }
                try {
                    transactions.begin(graph.databaseFile, request)
                    val id = store.adoptBegun(request)
                    tools.begin(id)
                    return id
                } catch (failure: Exception) {
                    try {
                        withContext(NonCancellable + Dispatchers.IO) {
                            transactions.rollback(graph.databaseFile, request.transactionId, request.lifecycleId, graph.isoNow())
                        }
                    } catch (cleanup: Exception) {
                        failure.addSuppressed(cleanup)
                        throw failure
                    }
                    throw failure
                }
            }
            override suspend fun discard(transactionId: String) {
                try {
                    rollbackProposal(transactionId)
                } finally { tools.finish(transactionId) }
            }
        }, tools::dispatch,
            preflightContext = { tools.readEffectiveItems() },
            scheduleVersion = { ScheduleRevision.read(graph.helper.readableDatabase) },
            publishPreview = { tid, version, publish ->
                store.previewIfCurrent(tid, version, publish)?.also(published) != null
            })
    }

    class Review internal constructor(
        val id: String,
        internal val snapshot: ChangeTransactionStore.Preview,
        internal val runId: Long,
        val indices: Set<Int>,
        val operations: List<com.example.qqaihelper.agent.ChangeOperation>,
    ) {
        val changes: List<Change> get() = snapshot.changes
    }

    suspend fun propose(
        request: String,
        onRead: (Int) -> Unit = {},
        onRound: (Int) -> Unit = {},
        choice: ConversationModels.Choice? = null,
    ): Review {
        var id: String? = null
        var runId: Long? = null
        try {
            return withContext(Dispatchers.IO) {
                operationLock.withLock {
                    graph.ensureColdStart()
                    check(runState.state.value.status != com.example.qqaihelper.agent.RunStatus.PREVIEW)
                    var snapshot: ChangeTransactionStore.Preview? = null
                    val loop = newLoop(choice) { snapshot = it }
                    val proposal = loop.propose(request, onProgress = { onRound(it.round) }, onRead = onRead)
                    id = proposal
                    tools.finish(proposal)
                    val generation = runState.state.value.runId
                    runId = generation
                    val preview = checkNotNull(snapshot)
                    Review(proposal, preview, generation, store.selectableIndices(preview), store.previewOperations(preview))
                }
            }
        } catch (failure: Throwable) {
            id?.let { proposal ->
                withContext(NonCancellable + Dispatchers.IO) {
                    operationLock.withLock {
                        store.rollback(proposal)
                        runId?.let(runState::rollback)
                    }
                }
            }
            throw failure
        }
    }

    private suspend fun rollbackProposal(id: String): ChangeTransactionStore.Status {
        val now = graph.isoNow()
        val transactions = transactionTools
        val request = store.currentProposalRequest(id)
        if (transactions == null || request == null) {
            return store.rollback(id, now)
        }
        val acknowledged = try {
            transactions.rollback(graph.databaseFile, request.transactionId, request.lifecycleId, now)
        } catch (failure: CancellationException) {
            throw failure
        } catch (failure: Exception) {
            // The rollback can commit even when the interpreter's reply is lost.
            if (!store.wasProposalRolledBack(request)) throw failure
            true
        }
        return if (acknowledged || store.wasProposalRolledBack(request)) {
            ChangeTransactionStore.Status.ROLLED_BACK
        } else {
            ChangeTransactionStore.Status.STALE
        }
    }

    suspend fun cancel(review: Review): ChangeTransactionStore.Status =
        withContext(NonCancellable + Dispatchers.IO) {
            operationLock.withLock {
                permission.require("rollback_transaction", RunPhase.ROLLBACK)
                rollbackProposal(review.id).also { runState.rollback(review.runId) }
            }
        }

    data class ConflictCheck(val version: Long, val indices: Set<Int>, val deleted: Set<Int>)

    suspend fun conflicts(review: Review, knownVersion: Long?): ConflictCheck? = withContext(Dispatchers.IO) {
        operationLock.withLock {
            val version = ScheduleRevision.read(graph.helper.readableDatabase)
            if (version == knownVersion) return@withLock null
            val rows = store.conflictingIndices(review.snapshot)
            val deleted = rows.filterTo(mutableSetOf()) { index ->
                val id = when (val op = review.operations[index - 1]) {
                    is com.example.qqaihelper.agent.ChangeOperation.Attach -> op.itemId
                    is com.example.qqaihelper.agent.ChangeOperation.SoftDelete -> op.itemId
                    else -> 0L
                }
                id > 0 && graph.items.get(id)?.let { it.deletedAt == null && it.mergedInto == null } != true
            }
            ConflictCheck(version, rows, deleted)
        }
    }

    suspend fun apply(review: Review, selected: Set<Int>? = null): ApplyResult = withContext(Dispatchers.IO) {
        operationLock.withLock {
            permission.require("commit_transaction", RunPhase.APPLY)
            check(review.changes.isNotEmpty())
            require(selected == null || selected.isNotEmpty() && review.indices.containsAll(selected))
            check(runState.apply(review.runId)) { "This organizer preview is no longer current" }
            val result = try {
                vault.prepare()
                val authorization = if (selected == null) store.confirmPreview(review.id, review.snapshot.snapshot)
                    else store.confirmPreview(review.id, review.snapshot.snapshot, selected)
                val writer = writers?.commit
                if (writer == null) {
                    store.apply(review.id, authorization, vault::save).also { store.consumeUndoAuthorization() }
                } else {
                    val request = store.preparePythonCommit(review.id, authorization, graph.isoNow())
                    vault.save(request.undo)
                    val ids = executeWriter(writer, request.payload, review.id, ChangeTransactionStore.Status.APPLIED)
                        ?: error("Organizer commit did not complete")
                    ApplyResult(ChangeTransactionStore.Status.APPLIED, ids)
                }
            } catch (failure: Exception) {
                if (selected != null && failure !is CancellationException &&
                    store.status(review.id) == ChangeTransactionStore.Status.PROPOSED) {
                    val conflicts = if (failure is SelectionConflict) failure.indices
                        else runCatching { store.conflictingIndices(review.snapshot) }.getOrDefault(emptySet())
                    if (conflicts.any(selected::contains)) {
                        vault.remove(review.id)
                        check(runState.resumeReview(review.runId))
                        throw SelectionConflict(conflicts)
                    }
                }
                store.rollback(review.id)
                runState.fail(review.runId, "Could not apply calendar proposal")
                throw failure
            }
            runState.applied(review.runId)
            scheduleReminderRecovery()
            result
        }
    }

    suspend fun latestUndo(): String? = withContext(Dispatchers.IO) {
        operationLock.withLock {
            graph.ensureColdStart()
            vault.newestFirst().firstOrNull { undoAuthorization(it) != null }
        }
    }

    suspend fun undo(id: String): ApplyResult = withContext(Dispatchers.IO) {
        operationLock.withLock {
            graph.ensureColdStart()
            permission.require("rollback_transaction", RunPhase.ROLLBACK)
            val authorization = undoAuthorization(id)
                ?: return@withLock ApplyResult(ChangeTransactionStore.Status.STALE)
            val writer = writers?.undo
            val result = if (writer == null) {
                store.rollbackApplied(authorization)
            } else {
                val payload = JSONObject()
                    .put("transaction_id", authorization.transactionId)
                    .put("token", authorization.token)
                    .put("now", graph.isoNow())
                val ids = executeWriter(writer, payload, id, ChangeTransactionStore.Status.ROLLED_BACK)
                if (ids == null) ApplyResult(ChangeTransactionStore.Status.STALE)
                else ApplyResult(ChangeTransactionStore.Status.ROLLED_BACK, ids)
            }
            result.also {
                if (it.status == ChangeTransactionStore.Status.ROLLED_BACK) {
                    vault.remove(id)
                    scheduleReminderRecovery()
                }
            }
        }
    }

    private suspend fun executeWriter(
        writer: PythonOrganizerWriter,
        payload: JSONObject,
        id: String,
        committed: ChangeTransactionStore.Status
    ): Set<Long>? = withContext(NonCancellable) {
        // The SQLite commit can succeed even if the bounded process loses its reply.
        val ids = try {
            writer.execute(graph.databaseFile, payload)
        } catch (failure: Exception) {
            if (store.status(id) != committed) throw failure
            null
        }
        if (store.status(id) == committed) ids ?: emptySet()
        else {
            check(ids == null) { "Unexpected organizer transaction state" }
            null
        }
    }

    private fun undoAuthorization(id: String): ChangeTransactionStore.UndoAuthorization? {
        val token = try { vault.load(id) } catch (_: java.security.GeneralSecurityException) { null }
            ?: return null
        return store.resumeUndoAuthorization(id, token).also { if (it == null) vault.remove(id) }
    }

    private suspend fun scheduleReminderRecovery() = recoverOrganizerReminders(
        enqueue = { ReminderRecoveryWorker.enqueueIfPending(graph.appContextValue, graph.helper)?.await() },
        drain = { ReminderRecoveryWorker.drain(graph.appContextValue, graph.helper) }
    )
}
