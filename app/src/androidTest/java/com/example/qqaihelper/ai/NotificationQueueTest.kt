package com.example.qqaihelper.ai

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.example.qqaihelper.AppLogger
import com.example.qqaihelper.data.AnalysisRequest
import com.example.qqaihelper.data.AppGraph
import com.example.qqaihelper.data.InputSource
import com.example.qqaihelper.data.ScheduleDbHelper
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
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
    fun fullQueueSuspendsAndCancellingAWaiterAllowsRetry() = runBlocking {
        withTimeout(20_000) {
            val firstStarted = CompletableDeferred<Unit>()
            val releaseFirst = CompletableDeferred<Unit>()
            val retryCalls = AtomicInteger()
            val model = object : LlmClient {
                override suspend fun complete(system: String, user: String, timeoutMs: Long): String {
                    when (user.substringAfter("正文：\n")) {
                        "hold" -> {
                            firstStarted.complete(Unit)
                            releaseFirst.await()
                        }
                        "retry" -> retryCalls.incrementAndGet()
                    }
                    return """{"action":"ignore","confidence":0.9,"reason":"test"}"""
                }
            }
            val owner = checkNotNull(coroutineContext[Job])
            val first = graph.enqueueNotification(request("hold"), owner, coordinator(model))
            firstStarted.await()

            val buffered = (0 until 64).map { index ->
                graph.enqueueNotification(request("buffer-$index"), owner, coordinator(model))
            }
            val waiting = async(start = CoroutineStart.UNDISPATCHED) {
                graph.enqueueNotification(request("retry"), owner, coordinator(model))
            }
            assertFalse(waiting.isCompleted)
            waiting.cancelAndJoin()
            assertEquals(0, retryCalls.get())

            val retry = async(start = CoroutineStart.UNDISPATCHED) {
                graph.enqueueNotification(request("retry"), owner, coordinator(model))
            }
            assertFalse(retry.isCompleted)
            releaseFirst.complete(Unit)
            first.await()
            buffered.forEach { it.await() }
            retry.await().await()
            assertEquals(1, retryCalls.get())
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
