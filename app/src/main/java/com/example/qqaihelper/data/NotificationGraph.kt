package com.example.qqaihelper.data

import com.example.qqaihelper.AppLogger
import com.example.qqaihelper.ai.AnalysisCoordinator
import com.example.qqaihelper.ai.DecisionApplier
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.withContext

/** Owns durable notification-processing state and its bounded execution queue. */
internal class NotificationGraph(
    private val clock: Clock,
    private val helper: ScheduleDbHelper,
    private val events: EventRepository,
    private val analysisCoordinator: () -> AnalysisCoordinator,
    private val decisionApplier: () -> DecisionApplier,
) {
    val processing = NotificationProcessingStore(helper)

    private class Work(
        val processingId: String,
        val request: AnalysisRequest,
        val coordinator: AnalysisCoordinator,
        val beforeAttempt: suspend (Int) -> Boolean,
        val maxAttempts: Int,
        val owner: Job,
    ) {
        val queuedAt = System.nanoTime()
        val result = CompletableDeferred<List<Long>>()
        val lifetime = Job(owner)
    }

    private fun newWork(
        processingId: String,
        request: AnalysisRequest,
        owner: Job,
        coordinator: AnalysisCoordinator,
        maxAttempts: Int,
        beforeAttempt: suspend (Int) -> Boolean,
    ): Work = Work(processingId, request, coordinator, beforeAttempt, maxAttempts, owner).also { work ->
        work.lifetime.invokeOnCompletion { if (work.lifetime.isCancelled) work.result.cancel() }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val queue = Channel<Work>(capacity = 64, onUndeliveredElement = { work ->
        processing.transition(work.processingId, NotificationProcessingStore.Status.CANCELLED, clock.now())
        work.result.cancel()
        work.lifetime.complete()
    })
    private val worker by lazy {
        scope.launch {
            for (work in queue) {
                try {
                    if (!work.result.isActive) {
                        processing.transition(work.processingId, NotificationProcessingStore.Status.CANCELLED, clock.now())
                        continue
                    }
                    processing.markRunning(work.processingId, clock.now())
                    AppLogger.d("Notification queue wait: ${(System.nanoTime() - work.queuedAt) / 1_000_000} ms")
                    supervisorScope {
                        val task = async(start = CoroutineStart.LAZY) { process(work) }
                        val cancelTask = work.result.invokeOnCompletion { if (work.result.isCancelled) task.cancel() }
                        try {
                            work.result.complete(task.await())
                        } finally {
                            cancelTask.dispose()
                        }
                    }
                } catch (error: CancellationException) {
                    processing.transition(work.processingId, NotificationProcessingStore.Status.CANCELLED, clock.now())
                    work.result.cancel(error)
                    currentCoroutineContext().ensureActive()
                } catch (error: Exception) {
                    processing.transition(
                        work.processingId,
                        NotificationProcessingStore.Status.FAILED,
                        clock.now(),
                        errorKind = safeFailureType(error),
                    )
                    if (work.result.completeExceptionally(error)) {
                        AppLogger.e("Notification processing failed: ${safeFailureType(error)}")
                    }
                } finally {
                    work.lifetime.complete()
                }
            }
        }
    }

    suspend fun enqueue(
        request: AnalysisRequest,
        owner: Job,
        coordinator: AnalysisCoordinator = analysisCoordinator(),
        maxAttempts: Int = 1,
        beforeAttempt: suspend (Int) -> Boolean = { true },
    ): Deferred<List<Long>> {
        require(request.source == InputSource.NOTIFICATION && maxAttempts >= 1)
        return submit {
            val id = processing.enqueue(request, clock.now())
            if (processing.get(id)?.status == NotificationProcessingStore.Status.QUEUED) {
                newWork(id, request, owner, coordinator, maxAttempts, beforeAttempt)
            } else null
        }
    }

    suspend fun retry(
        processingId: String,
        owner: Job,
        coordinator: AnalysisCoordinator = analysisCoordinator(),
        maxAttempts: Int = 1,
        beforeAttempt: suspend (Int) -> Boolean = { true },
    ): Deferred<List<Long>> {
        require(maxAttempts >= 1)
        return submit {
            val entry = processing.prepareRetry(processingId, clock.now())
                ?: error("This notification is no longer available for retry or the queue is full")
            newWork(processingId, entry.request, owner, coordinator, maxAttempts, beforeAttempt)
        }
    }

    private suspend fun submit(claim: () -> Work?): Deferred<List<Long>> {
        currentCoroutineContext().ensureActive()
        var claimed: Work? = null
        try {
            // Keep the handle even if dispatch back from IO is cancelled after SQLite committed.
            val work = withContext(Dispatchers.IO) { claim().also { claimed = it } }
                ?: return CompletableDeferred<List<Long>>().also {
                    it.completeExceptionally(IllegalStateException("Notification queue is full"))
                }
            currentCoroutineContext().ensureActive()
            worker.start()
            queue.send(work)
            return work.result
        } catch (error: Exception) {
            claimed?.let { work ->
                work.result.cancel()
                work.lifetime.complete()
                withContext(NonCancellable + Dispatchers.IO) {
                    processing.transition(work.processingId, NotificationProcessingStore.Status.CANCELLED, clock.now())
                }
            }
            throw error
        }
    }

    suspend fun analyze(
        request: AnalysisRequest,
        coordinator: AnalysisCoordinator = analysisCoordinator(),
    ): List<Long> = enqueue(request, checkNotNull(currentCoroutineContext()[Job]), coordinator).await()

    private suspend fun process(work: Work): List<Long> {
        val exposures = mutableListOf<List<Long>>()
        val execution = currentCoroutineContext()
        fun ensureActive() {
            work.owner.ensureActive()
            execution.ensureActive()
            work.result.ensureActive()
        }
        fun readContext(now: Long) = work.coordinator.notificationContext(work.request, events, now)
        var committed = false

        try {
            for (allowReplan in listOf(true, false)) {
                val analysis = plan(work, exposures, ::ensureActive, ::readContext)
                if (analysis == null) {
                    processing.transition(
                        work.processingId,
                        NotificationProcessingStore.Status.WAITING_MODEL,
                        clock.now(),
                        errorKind = "ModelUnavailable",
                    )
                    return emptyList()
                }
                ensureActive()
                val result = decisionApplier().applyQueuedNotification(
                    work.request, analysis, allowReplan, ::ensureActive, ::readContext, work.processingId,
                ) ?: continue
                committed = true
                AppLogger.d("统一分析完成：items=${result.itemIds.size}, draft=${result.draftId}")
                return result.itemIds
            }
            error("Final notification attempt must apply or draft")
        } finally {
            if (committed || (execution[Job]?.isActive == true && work.owner.isActive && work.result.isActive)) {
                exposures.forEach(work.coordinator::recordExposure)
            }
        }
    }

    private suspend fun plan(
        work: Work,
        exposures: MutableList<List<Long>>,
        ensureActive: () -> Unit,
        readContext: (Long) -> AnalysisCoordinator.NotificationContext,
    ): AnalysisCoordinator.NotificationAttempt? {
        for (attempt in 1..work.maxAttempts) {
            ensureActive()
            if (!work.beforeAttempt(attempt)) return null
            ensureActive()
            try {
                val context = helper.readableDatabase.inTransaction {
                    ensureActive()
                    readContext(clock.now())
                }
                ensureActive()
                return work.coordinator.analyzeNotification(context) { exposures.add(it) }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                AppLogger.e("第 $attempt 次统一分析失败: ${error.javaClass.simpleName}")
                if (attempt == work.maxAttempts) throw error
            }
        }
        error("Unreachable notification failure-retry state")
    }

    fun close() {
        scope.cancel()
        queue.cancel()
    }

    private fun safeFailureType(error: Throwable): String =
        error.javaClass.simpleName.takeIf { it.matches(Regex("[A-Za-z0-9_$]{1,64}")) } ?: "UnknownException"
}
