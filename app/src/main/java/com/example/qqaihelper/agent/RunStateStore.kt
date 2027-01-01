package com.example.qqaihelper.agent

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.atomic.AtomicLong

/** In-memory run state; generation checks make callbacks from older runs harmless. */
class RunStateStore {
    private val sequence = AtomicLong(0)
    private val mutableState = MutableStateFlow(RunState())
    val state: StateFlow<RunState> = mutableState.asStateFlow()

    @Synchronized fun start(): Long {
        val id = sequence.incrementAndGet()
        mutableState.value = RunState(id, RunStatus.PROPOSING, 0, "")
        return id
    }

    @Synchronized fun progress(runId: Long, round: Int, message: String): Boolean = update(runId, setOf(RunStatus.PROPOSING), round, message)
    @Synchronized fun preview(runId: Long, message: String): Boolean = transition(runId, setOf(RunStatus.PROPOSING), RunStatus.PREVIEW, message)
    @Synchronized fun apply(runId: Long): Boolean = transition(runId, setOf(RunStatus.PREVIEW), RunStatus.APPLYING, "Applying")
    @Synchronized fun resumeReview(runId: Long): Boolean = transition(runId, setOf(RunStatus.APPLYING), RunStatus.PREVIEW, "Review conflicts")
    @Synchronized fun applied(runId: Long): Boolean = transition(runId, setOf(RunStatus.APPLYING), RunStatus.APPLIED, "Applied")
    @Synchronized fun rollback(runId: Long): Boolean = transition(runId, setOf(RunStatus.PROPOSING, RunStatus.PREVIEW, RunStatus.APPLYING), RunStatus.ROLLED_BACK, "Rolled back")
    @Synchronized fun cancel(runId: Long): Boolean = rollback(runId)
    @Synchronized fun fail(runId: Long, message: String): Boolean = transition(runId, setOf(RunStatus.PROPOSING, RunStatus.PREVIEW, RunStatus.APPLYING), RunStatus.FAILED, message)

    private fun update(runId: Long, allowed: Set<RunStatus>, round: Int, message: String): Boolean {
        val current = mutableState.value
        if (current.runId != runId || current.status !in allowed || round < current.round) return false
        mutableState.value = current.copy(round = round, message = message)
        return true
    }

    private fun transition(runId: Long, allowed: Set<RunStatus>, status: RunStatus, message: String): Boolean {
        val current = mutableState.value
        if (current.runId != runId || current.status !in allowed) return false
        mutableState.value = current.copy(status = status, message = message)
        return true
    }
}
