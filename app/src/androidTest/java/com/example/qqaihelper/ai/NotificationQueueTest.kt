package com.example.qqaihelper.ai

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.example.qqaihelper.AppLogger
import com.example.qqaihelper.data.AnalysisRequest
import com.example.qqaihelper.data.AppGraph
import com.example.qqaihelper.data.InputSource
import com.example.qqaihelper.data.NotificationProcessingStore
import com.example.qqaihelper.data.NotificationProcessingStore.Status
import com.example.qqaihelper.data.ScheduleDbHelper
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.Job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.atomic.AtomicInteger

@RunWith(AndroidJUnit4::class)
class NotificationQueueTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private lateinit var graph: AppGraph

    @Before
    fun setUp() {
        context.deleteDatabase(ScheduleDbHelper.DATABASE_NAME)
        graph = AppGraph(context)
    }

    @After
    fun tearDown() {
        graph.close()
        context.deleteDatabase(ScheduleDbHelper.DATABASE_NAME)
    }

    @Test
    fun fullQueueRejectsWorkAndCancelledWaiterIsNotReplayedOnRetry() = runBlocking {
        withTimeout(30_000) {
            val firstStarted = CompletableDeferred<Unit>()
            val releaseFirst = CompletableDeferred<Unit>()
            val retryCalls = AtomicInteger()
            val cancelledCalls = AtomicInteger()
            val model = object : LlmClient {
                override suspend fun complete(system: String, user: String, timeoutMs: Long): String {
                    when (user.substringAfter("正文：\n")) {
                        "hold" -> {
                            firstStarted.complete(Unit)
                            releaseFirst.await()
                        }
                        "retry" -> retryCalls.incrementAndGet()
                        "cancel" -> cancelledCalls.incrementAndGet()
                    }
                    return """{"action":"ignore","confidence":0.9,"reason":"test"}"""
                }
            }
            val owner = checkNotNull(coroutineContext[Job])
            val first = graph.enqueueNotification(request("hold"), owner, coordinator(model))
            firstStarted.await()

            val journal = graph.notificationProcessing
            fun entry(text: String) = journal.listRecent().single { it.request.rawContent == text }

            // The durable limit counts the running request and the queued waiter.
            val waiting = graph.enqueueNotification(request("cancel"), owner, coordinator(model))
            val buffered = (0 until NotificationProcessingStore.MAX_PENDING - 2).map { index ->
                graph.enqueueNotification(request("buffer-$index"), owner, coordinator(model))
            }
            val refused = try {
                assertEquals(Status.RUNNING, entry("hold").status)
                assertEquals(Status.QUEUED, entry("cancel").status)
                assertEquals(NotificationProcessingStore.MAX_PENDING, journal.listRecoverable().size)
                val overflow = graph.enqueueNotification(request("retry"), owner, coordinator(model))
                val failure = runCatching { overflow.await() }.exceptionOrNull()
                assertTrue(failure is IllegalStateException)
                val rejected = entry("retry")
                assertEquals(Status.FAILED, rejected.status)
                assertEquals("QueueFull", rejected.errorKind)
                assertEquals(0, rejected.attempt)
                val premature = runCatching { graph.retryNotification(rejected.id, owner, coordinator(model)) }
                assertTrue(premature.exceptionOrNull() is IllegalStateException)
                assertEquals(rejected, journal.get(rejected.id))
                assertEquals(NotificationProcessingStore.MAX_PENDING, journal.listRecoverable().size)
                assertFalse(waiting.isCompleted)
                waiting.cancelAndJoin()
                assertTrue(waiting.isCancelled)
                assertEquals(0, retryCalls.get())
                rejected.id
            } finally {
                releaseFirst.complete(Unit)
            }
            first.await()
            buffered.forEach { it.await() }
            assertEquals(0, cancelledCalls.get())
            assertEquals(Status.CANCELLED, entry("cancel").status)
            assertEquals(0, entry("cancel").attempt)
            assertTrue(journal.listRecoverable().isEmpty())

            val retry = graph.retryNotification(refused, owner, coordinator(model))
            val duplicate = runCatching { graph.retryNotification(refused, owner, coordinator(model)) }
            assertTrue(duplicate.exceptionOrNull() is IllegalStateException)
            retry.await()
            assertEquals(1, retryCalls.get())
            assertEquals(Status.IGNORED, entry("retry").status)
            assertEquals(1, entry("retry").attempt)
        }
    }

    @Test
    fun queuedNotificationsRetainFifoOrder() = runBlocking {
        withTimeout(20_000) {
            val firstStarted = CompletableDeferred<Unit>()
            val releaseFirst = CompletableDeferred<Unit>()
            val observed = java.util.Collections.synchronizedList(mutableListOf<String>())
            val model = object : LlmClient {
                override suspend fun complete(system: String, user: String, timeoutMs: Long): String {
                    val body = user.substringAfter("正文：\n")
                    observed += body
                    if (body == "system-first") {
                        firstStarted.complete(Unit)
                        releaseFirst.await()
                    }
                    return """{"action":"ignore","confidence":0.9,"reason":"test"}"""
                }
            }
            val owner = checkNotNull(coroutineContext[Job])
            val first = graph.enqueueNotification(request("system-first"), owner, coordinator(model))
            firstStarted.await()
            val second = graph.enqueueNotification(request("system-second"), owner, coordinator(model))
            val third = graph.enqueueNotification(request("system-third"), owner, coordinator(model))
            releaseFirst.complete(Unit)
            first.await()
            second.await()
            third.await()
            assertEquals(listOf("system-first", "system-second", "system-third"), observed)
        }
    }

    @Test
    fun transientModelFailureRetriesBeforeProcessingTheNextNotification() = runBlocking {
        withTimeout(20_000) {
            val calls = mutableListOf<String>()
            val model = object : LlmClient {
                override suspend fun complete(system: String, user: String, timeoutMs: Long): String {
                    calls += user.substringAfter("正文：\n")
                    if (calls.size == 1) throw java.io.IOException("simulated outage")
                    return """{"action":"ignore","confidence":0.9,"reason":"test"}"""
                }
            }
            val owner = checkNotNull(coroutineContext[Job])
            val first = graph.enqueueNotification(request("first"), owner, coordinator(model), maxAttempts = 2)
            val second = graph.enqueueNotification(request("second"), owner, coordinator(model))
            first.await()
            second.await()
            assertEquals(listOf("first", "first", "second"), calls)
        }
    }

    @Test
    fun terminalFailureIsLoggedWithoutAwaitingResultOrLeakingContent() = runBlocking {
        withTimeout(20_000) {
            AppLogger.init(context)
            val secret = "private-failure-message"
            val owner = checkNotNull(coroutineContext[Job])
            val model = object : LlmClient {
                override suspend fun complete(system: String, user: String, timeoutMs: Long): String =
                    """{"action":"ignore","confidence":0.9,"reason":"test"}"""
            }
            val coordinator = coordinator(model)
            graph.enqueueNotification(request(secret), owner, coordinator) {
                throw QueueTestFailure(secret)
            }
            // Single FIFO consumer finishes the first work (including its logging) before this result.
            graph.enqueueNotification(request("sentinel"), owner, coordinator).await()
            val log = AppLogger.getLogFile().readText()
            assertTrue(log.contains("Notification processing failed: QueueTestFailure"))
            assertFalse(log.contains(secret))
        }
    }

    private class QueueTestFailure(message: String) : RuntimeException(message)

    private fun coordinator(model: LlmClient) =
        AnalysisCoordinator(graph.items, graph.profiles, model, AppGraph.SystemClock)

    private fun request(text: String) =
        AnalysisRequest(InputSource.NOTIFICATION, text, "test.app", "Sender", null)
}
