package com.example.qqaihelper.ui

import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import com.example.qqaihelper.HomeActivity
import com.example.qqaihelper.agent.SelectionConflict
import kotlinx.coroutines.cancelAndJoin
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
    enum class Notice { NONE, EMPTY, NO_PROGRESS, TIMEOUT, FAILED, APPLIED, UNDONE, STALE, CHANGING }
    data class State(
        val stage: Stage = Stage.READY,
        val count: Int? = null,
        val round: Int = 0,
        val review: OrganizeController.Review? = null,
        val selected: Set<Int> = emptySet(),
        val conflicts: Set<Int> = emptySet(),
        val deleted: Set<Int> = emptySet(),
        val undoId: String? = null,
        val notice: Notice = Notice.NONE,
        val revision: Int = 0
    ) {
        val canApply get() = stage == Stage.REVIEW && selected.isNotEmpty() && selected.none(conflicts::contains)
        val complete get() = stage == Stage.READY && (notice == Notice.APPLIED || notice == Notice.UNDONE)
    }

    private val mutable = MutableStateFlow(State())
    val state = mutable.asStateFlow()
    private var proposal: Job? = null

    private var reviewedVersion: Long? = null
    @Volatile private var generation = 0L

    fun loadUndo() {
        if (state.value.stage == Stage.READY) viewModelScope.launch { refreshUndo() }
    }

    fun acknowledge() {
        if (state.value.stage == Stage.READY) mutable.value = state.value.copy(notice = Notice.NONE)
    }

    fun propose(request: String, choice: ConversationModels.Choice? = null) {
        if (mutable.value.stage != Stage.READY || request.isBlank()) return
        val ticket = ++generation
        reviewedVersion = null
        mutable.value = mutable.value.copy(stage = Stage.PROPOSING, count = null, round = 0, notice = Notice.NONE)
        proposal = viewModelScope.launch {
            try {
                val review = controller.propose(request,
                    onRead = { count -> mutable.compareAndUpdate { if (ticket == generation) it.copy(count = count) else it } },
                    onRound = { round -> mutable.compareAndUpdate { if (ticket == generation) it.copy(round = round) else it } },
                    choice = choice)
                if (review.indices.isEmpty() || ticket != generation) {
                    controller.cancel(review)
                    if (ticket == generation) finish(Notice.EMPTY)
                } else {
                    mutable.value = mutable.value.copy(stage = Stage.REVIEW, review = review, selected = review.indices)
                }
            } catch (cancelled: CancellationException) {
                if (ticket == generation) finish(Notice.NONE)
                throw cancelled
            } catch (failure: Exception) {
                if (ticket != generation) return@launch
                finish(when ((failure as? AgentLoopFailure)?.message) {
                    "Calendar changed too often during proposal" -> Notice.CHANGING
                    "Calendar proposal stopped after three rounds without tools" -> Notice.NO_PROGRESS
                    "Calendar proposal round timed out" -> Notice.TIMEOUT
                    else -> Notice.FAILED
                })
            }
        }
    }

    fun toggle(index: Int) {
        val current = state.value
        if (current.stage != Stage.REVIEW || current.review?.indices?.contains(index) != true) return
        val selected = if (index in current.selected) current.selected - index
            else if (index !in current.conflicts) current.selected + index else return
        mutable.value = current.copy(selected = selected)
    }

    suspend fun refreshConflicts() {
        val current = state.value
        val review = current.review ?: return
        if (current.stage != Stage.REVIEW) return
        try {
            val check = controller.conflicts(review, reviewedVersion) ?: return
            if (state.value.review === review && state.value.stage == Stage.REVIEW) {
                reviewedVersion = check.version
                mutable.value = state.value.copy(conflicts = check.indices, deleted = check.deleted)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // Commit always verifies the checked rows, even if this local refresh failed.
            reviewedVersion = null
        }
    }

    fun confirm() {
        val current = state.value
        val review = current.review ?: return
        if (!current.canApply) return
        runAction { if (controller.apply(review, current.selected).status == Status.APPLIED) Notice.APPLIED else Notice.FAILED }
    }

    fun undo() {
        val id = mutable.value.undoId ?: return
        if (mutable.value.stage != Stage.READY) return
        runAction { if (controller.undo(id).status == Status.ROLLED_BACK) Notice.UNDONE else Notice.STALE }
    }

    fun abandon() {
        val current = state.value
        if (current.stage != Stage.PROPOSING && current.stage != Stage.REVIEW) return
        ++generation
        mutable.value = current.copy(stage = Stage.WORKING, review = null)
        val job = proposal
        job?.cancel()
        // Staging cleanup outlives the activity. Do not start another run until it completes.
        CoroutineScope(Dispatchers.Main.immediate).launch {
            try {
                job?.cancelAndJoin()
                current.review?.let { controller.cancel(it) }
                finish(Notice.NONE)
            } catch (_: Exception) { finish(Notice.FAILED) }
        }
    }

    override fun onCleared() { abandon() }

    private fun runAction(action: suspend () -> Notice) {
        ++generation
        mutable.value = mutable.value.copy(stage = Stage.WORKING)
        viewModelScope.launch {
            val notice = try { action() } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (conflict: SelectionConflict) {
                reviewedVersion = null
                mutable.value = mutable.value.copy(stage = Stage.REVIEW, conflicts = conflict.indices)
                return@launch
            } catch (_: Exception) { Notice.FAILED }
            val undo = readUndo()
            val changed = notice == Notice.APPLIED || notice == Notice.UNDONE
            finish(notice, undo, changed)
        }
    }

    private suspend fun refreshUndo() {
        val ticket = generation
        val undo = readUndo()
        if (ticket == generation) mutable.compareAndUpdate { it.copy(undoId = undo) }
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

    companion object {
        fun shared(activity: FragmentActivity) = ViewModelProvider(activity, object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                require(modelClass == OrganizeViewModel::class.java)
                return OrganizeViewModel(HomeActivity.graphFor(activity.application).organizer) as T
            }
        })[OrganizeViewModel::class.java]
    }
}
