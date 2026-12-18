package com.example.qqaihelper.ai

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.example.qqaihelper.AppLogger
import com.example.qqaihelper.data.AnalysisRequest
import com.example.qqaihelper.data.AppGraph
import com.example.qqaihelper.data.InputSource
import com.example.qqaihelper.data.ScheduleDbHelper
import com.example.qqaihelper.filter.NotificationDeduplicator
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.atomic.AtomicInteger

@RunWith(AndroidJUnit4::class)
class WebhookNotificationAdmissionTest {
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
    fun fullQueueRejectsWebhookWithoutDedupAndSameTextCanRetry() = runBlocking {
        withTimeout(20_000) {
            val firstStarted = CompletableDeferred<Unit>()
            val releaseFirst = CompletableDeferred<Unit>()
            val webhookCalls = AtomicInteger()
            val model = object : LlmClient {
                override suspend fun complete(system: String, user: String, timeoutMs: Long): String {
                    when (user.substringAfter("正文：\n")) {
                        "hold" -> {
                            firstStarted.complete(Unit)
                            releaseFirst.await()
                        }
                        "webhook" -> webhookCalls.incrementAndGet()
                    }
                    return """{"action":"ignore","confidence":0.9,"reason":"test"}"""
                }
            }
            val owner = checkNotNull(coroutineContext[Job])
            val first = graph.tryEnqueueNotification(request("hold"), owner, coordinator(model))
            assertNotNull(first)
            firstStarted.await()

            val buffered = (0 until 64).map { index ->
                checkNotNull(graph.tryEnqueueNotification(request("buffer-$index"), owner, coordinator(model)))
            }
            val deduplicator = NotificationDeduplicator()
            val busy = deduplicator.admit("webhook", "title", "webhook", 0) {
                graph.tryEnqueueNotification(request("webhook"), owner, coordinator(model)) != null
            }
            assertEquals(NotificationDeduplicator.Admission.BUSY, busy)
            assertEquals(0, webhookCalls.get())

            releaseFirst.complete(Unit)
            checkNotNull(first).await()
            buffered.forEach { it.await() }

            var retry: Deferred<List<Long>>? = null
            val accepted = deduplicator.admit("webhook", "title", "webhook", 1) {
                retry = graph.tryEnqueueNotification(request("webhook"), owner, coordinator(model))
                retry != null
            }
            assertEquals(NotificationDeduplicator.Admission.ACCEPTED, accepted)
            checkNotNull(retry).await()
            assertEquals(1, webhookCalls.get())
            assertEquals(
                NotificationDeduplicator.Admission.DUPLICATE,
                deduplicator.admit("webhook", "title", "webhook", 2) {
                    graph.tryEnqueueNotification(request("webhook"), owner, coordinator(model)) != null
                }
            )
        }
    }

    @Test
    fun mixedSystemAndWebhookWorkRetainsOneFifoOrder() = runBlocking {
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
            var webhook: Deferred<List<Long>>? = null
            assertEquals(
                NotificationDeduplicator.Admission.ACCEPTED,
                NotificationDeduplicator().admit("webhook", "title", "webhook-third", 0) {
                    webhook = graph.tryEnqueueNotification(request("webhook-third"), owner, coordinator(model))
                    webhook != null
                }
            )
            releaseFirst.complete(Unit)
            first.await()
            second.await()
            checkNotNull(webhook).await()
            assertEquals(listOf("system-first", "system-second", "webhook-third"), observed)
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
            assertNotNull(graph.tryEnqueueNotification(request(secret), owner, coordinator) {
                throw WebhookTestFailure(secret)
            })
            // Single FIFO consumer finishes the first work (including its logging) before this result.
            checkNotNull(graph.tryEnqueueNotification(request("sentinel"), owner, coordinator)).await()
            val log = AppLogger.getLogFile().readText()
            assertTrue(log.contains("Notification processing failed: WebhookTestFailure"))
            assertFalse(log.contains(secret))
        }
    }

    private class WebhookTestFailure(message: String) : RuntimeException(message)

    private fun coordinator(model: LlmClient) =
        AnalysisCoordinator(graph.items, graph.profiles, model, AppGraph.SystemClock)

    private fun request(text: String) =
        AnalysisRequest(InputSource.NOTIFICATION, text, "webhook.test", "Webhook", null)
}
