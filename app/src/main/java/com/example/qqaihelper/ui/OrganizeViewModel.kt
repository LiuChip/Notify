package com.example.qqaihelper.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.qqaihelper.agent.AgentLoopFailure
import com.example.qqaihelper.agent.ChangeTransactionStore.Status
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

internal class OrganizeViewModel(private val controller: OrganizeController) : ViewModel() {
    enum class Stage { READY, PROPOSING, REVIEW, WORKING }
    enum class Notice { NONE, EMPTY, NO_PROGRESS, TIMEOUT, FAILED, APPLIED, UNDONE, STALE }
    data class State(
        val stage: Stage = Stage.READY,
        val count: Int? = null,
        val round: Int = 0,
        val review: OrganizeController.Review? = null,
        val undoId: String? = null,
        val notice: Notice = Notice.NONE,
        val revision: Int = 0
    )

    private val mutable = MutableStateFlow(State())
    val state = mutable.asStateFlow()
    private var proposal: Job? = null

    init {
        viewModelScope.launch { refreshUndo() }
    }

    fun propose(request: String) {
        if (mutable.value.stage != Stage.READY || request.isBlank()) return
        mutable.value = mutable.value.copy(stage = Stage.PROPOSING, count = null, round = 0, notice = Notice.NONE)
        proposal = viewModelScope.launch {
            try {
                val review = controller.propose(request,
                    onRead = { count -> mutable.compareAndUpdate { it.copy(count = count) } },
                    onRound = { round -> mutable.compareAndUpdate { it.copy(round = round) } })
                if (review.changes.isEmpty()) {
                    controller.cancel(review)
                    finish(Notice.EMPTY)
                } else {
                    mutable.value = mutable.value.copy(stage = Stage.REVIEW, review = review)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                finish(when ((failure as? AgentLoopFailure)?.message) {
                    "Calendar proposal stopped after three rounds without tools" -> Notice.NO_PROGRESS
                    "Calendar proposal round timed out" -> Notice.TIMEOUT
                    else -> Notice.FAILED
                })
            }
        }
    }

    fun confirm() {
        val review = mutable.value.review ?: return
        if (mutable.value.stage != Stage.REVIEW) return
        runAction { if (controller.apply(review).status == Status.APPLIED) Notice.APPLIED else Notice.FAILED }
    }

    fun undo() {
        val id = mutable.value.undoId ?: return
        if (mutable.value.stage != Stage.READY) return
        runAction { if (controller.undo(id).status == Status.ROLLED_BACK) Notice.UNDONE else Notice.STALE }
    }

    fun abandon() {
        if (mutable.value.stage == Stage.PROPOSING) proposal?.cancel()
        if (mutable.value.stage != Stage.REVIEW) return
        val review = mutable.value.review ?: return
        mutable.value = mutable.value.copy(stage = Stage.WORKING, review = null)
        // The dialog is being removed; rollback must outlive its ViewModel scope.
        CoroutineScope(Dispatchers.IO).launch {
            try { controller.cancel(review) } catch (_: Exception) { /* Cold start retries abandoned staging. */ }
        }
    }

    override fun onCleared() { abandon() }

    private fun runAction(action: suspend () -> Notice) {
        mutable.value = mutable.value.copy(stage = Stage.WORKING)
        viewModelScope.launch {
            val notice = try { action() } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) { Notice.FAILED }
            val undo = readUndo()
            val changed = notice == Notice.APPLIED || notice == Notice.UNDONE
            finish(notice, undo, changed)
        }
    }

    private suspend fun refreshUndo() {
        val undo = readUndo()
        mutable.compareAndUpdate { it.copy(undoId = undo) }
    }

    private suspend fun readUndo(): String? = try {
        controller.latestUndo()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) { null }

    private fun finish(notice: Notice, undoId: String? = mutable.value.undoId, changed: Boolean = false) {
        mutable.value = State(undoId = undoId, notice = notice, revision = mutable.value.revision + if (changed) 1 else 0)
    }

    private fun MutableStateFlow<State>.compareAndUpdate(transform: (State) -> State) {
        while (true) {
            val old = value
            if (compareAndSet(old, transform(old))) return
        }
    }
}
