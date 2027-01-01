package com.example.qqaihelper.ai

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.example.qqaihelper.data.AiUndoRepository
import com.example.qqaihelper.data.DraftRepository
import com.example.qqaihelper.data.ScheduleTime
import com.example.qqaihelper.data.AnalysisRequest
import com.example.qqaihelper.data.AppGraph
import com.example.qqaihelper.data.Clock
import com.example.qqaihelper.data.InputSource
import com.example.qqaihelper.data.NotificationProcessingStore
import com.example.qqaihelper.data.ScheduleDbHelper
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class NotificationSerializationTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    @Volatile private var now = 1_800_000_000_000L
    @Volatile private var beforeClockRead: (() -> Unit)? = null
    private val clock = object : Clock {
        override fun now(): Long {
            beforeClockRead?.invoke()
            return this@NotificationSerializationTest.now
        }
    }
    private lateinit var graph: AppGraph

    @Before fun setUp() {
        context.deleteDatabase(ScheduleDbHelper.DATABASE_NAME)
        graph = AppGraph(context, clock)
    }

    @After fun tearDown() {
        graph.close()
        context.deleteDatabase(ScheduleDbHelper.DATABASE_NAME)
    }

    @Test fun queuedNotificationSeesTheCommittedContainerAndAppendsToIt() = runBlocking {
        withTimeout(10_000) {
            val aStarted = CompletableDeferred<Unit>()
            val releaseA = CompletableDeferred<Unit>()
            val bPrompt = CompletableDeferred<String>()
            val model = coordinator { user ->
                when (user.substringAfter("正文：\n")) {
                    "A" -> {
                        aStarted.complete(Unit)
                        releaseA.await()
                        create("Interview invitation", "Original interview details")
                    }
                    "B" -> {
                        bPrompt.complete(user)
                        val target = section(user, AnalysisPrompt.EFFECTIVE_SECTION).getJSONObject(0)
                        val event = target.getLong("event_id")
                        val item = target.getLong("id")
                        """{"action":"update","change_kind":"supplement","target_item_id":$item,"target_event_id":$event,"confidence":0.9,"reason":"same interview","content":"Interview room"}"""
                    }
                    else -> error("unexpected input")
                }
            }
            val a = async(start = CoroutineStart.UNDISPATCHED) { graph.analyzeNotification(request("A"), model).single() }
            aStarted.await()
            val b = async(start = CoroutineStart.UNDISPATCHED) {
                // Capture failure so an early B does not cancel A before we check ordering.
                runCatching { graph.analyzeNotification(request("B"), model).single() }
            }
            assertNull("B must not call the model while A is suspended", withTimeoutOrNull(400) { bPrompt.await() })
            releaseA.complete(Unit)
            val first = a.await()
            val second = checkNotNull(graph.items.get(b.await().getOrThrow()))
            val eventId = section(bPrompt.await(), AnalysisPrompt.EFFECTIVE_SECTION)
                .getJSONObject(0).getLong("event_id")
            assertEquals(first, second.id)
            assertEquals(eventId, second.eventId)
            assertEquals("Original interview details\n\nInterview room", second.content)
            assertEquals("Interview invitation", second.title)
            assertEquals("Interview invitation", graph.events.get(eventId)?.title)
            assertEquals("Original interview details", section(bPrompt.await(), AnalysisPrompt.EFFECTIVE_SECTION)
                .getJSONObject(0).getString("content"))
            assertEquals(1L, count("event"))
            assertEquals(1L, count("item"))
            assertEquals(1L, count("audit_log", "action='ai_notification_change'"))
            assertEquals(0L, count("draft"))
            // Supplements edit an existing item. Only creations own undo batches.
            val third = graph.analyzeNotification(request("C"), coordinator {
                create("Independent invitation", "Separate details")
            }).single()
            assertTrue(third != first)
            assertEquals(2L, count("item"))
            val undo = AiUndoRepository(context, graph.helper, clock)
            assertEquals(1, undo.undoLatestBatch())
            assertEquals(listOf(first), graph.items.queryEffective(now).map { it.id })
            assertEquals(second.content, graph.items.get(first)?.content)
            assertEquals("active", graph.events.get(eventId)?.status)
            assertEquals(1, undo.undoLatestBatch())
            assertEquals(emptyList<Long>(), graph.items.queryEffective(now).map { it.id })
            assertEquals("archived", graph.events.get(eventId)?.status)
            assertEquals(0, undo.undoLatestBatch())
        }
    }

    @Test fun containerEditInFlightRetriesAndThenWritesAgainstTheFreshContext() = runBlocking {
        val first = graph.items.get(graph.analyzeNotification(request("initial"), coordinator {
            create("Interview", "Original details")
        }).single())!!
        val eventId = first.eventId!!
        var attempts = 0
        val added = withTimeout(10_000) {
            val firstPrompt = CompletableDeferred<String>()
            val release = CompletableDeferred<Unit>()
            val result = async {
                graph.analyzeNotification(request("follow-up"), coordinator { prompt ->
                    if (++attempts == 1) {
                        firstPrompt.complete(prompt)
                        release.await()
                        update(eventId, first.id, "Stale room")
                    } else {
                        assertTrue(prompt.contains("Edited interview"))
                        assertEquals(1L, count("item"))
                        assertEquals(1L, count("audit_log", "action IN ('ai_create', 'ai_update')"))
                        update(eventId, first.id, "Fresh room")
                    }
                })
            }
            assertTrue(firstPrompt.await().contains("Interview"))
            graph.events.updateDetails(eventId, "Edited interview", null, null, now)
            release.complete(Unit)
            checkNotNull(graph.items.get(result.await().single()))
        }
        assertEquals(2, attempts)
        assertEquals(eventId, added.eventId)
        assertEquals(first.id, added.id)
        assertEquals("Fresh room", added.title)
        assertEquals(1L, count("item"))
        assertEquals(1L, count("audit_log", "action='ai_notification_change'"))
        assertEquals(0L, count("draft"))
    }

    @Test fun editsOnBothAttemptsLeaveOnlyUntargetedPendingDraft() = runBlocking {
        val first = graph.items.get(graph.analyzeNotification(request("initial"), coordinator {
            create("Interview", "Original details")
        }).single())!!
        val eventId = first.eventId!!
        var attempts = 0
        val result = graph.enqueueNotification(request("follow-up"), checkNotNull(currentCoroutineContext()[Job]),
            coordinator { prompt ->
                when (++attempts) {
                    1 -> editContent(first.id, "Edited once")
                    2 -> {
                        assertTrue(prompt.contains("Edited once"))
                        assertEquals(0L, count("draft"))
                        assertEquals(1L, count("item"))
                        editContent(first.id, "Edited twice")
                    }
                    else -> error("Only one refresh is allowed")
                }
                update(eventId, first.id, "Stale room $attempts")
            }, maxAttempts = 3).await()
        assertEquals(2, attempts)
        assertEquals(emptyList<Long>(), result)
        assertEquals(1L, count("item"))
        assertEquals(1L, count("event"))
        val draft = DraftRepository(graph.helper).listPending().single()
        assertEquals("follow-up", draft.rawContent)
        assertTrue(draft.reason.contains("重新确认"))
        assertTrue(org.json.JSONObject(draft.proposedJson).isNull("target_event_id"))
        assertTrue(org.json.JSONObject(draft.proposedJson).isNull("target_item_id"))
        assertEquals(1L, count("audit_log", "action='ai_stale_context'"))
    }

    @Test fun profileEditInvalidatesWithoutAnItemChange() = runBlocking {
        val profile = graph.profiles.insert("Original preference", 0.8, null, null, now)
        var attempts = 0
        val id = graph.analyzeNotification(request("preference notice"), coordinator { prompt ->
            if (++attempts == 1) {
                assertTrue(prompt.contains("Original preference"))
                graph.profiles.upsertUserFact(profile, "Edited preference", 0.8, null, null, now)
                create("Stale result", "Details")
            } else {
                assertTrue(prompt.contains("Edited preference"))
                assertEquals(0L, count("item"))
                create("Fresh result", "Details")
            }
        }).single()
        assertEquals(2, attempts)
        assertEquals("Fresh result", graph.items.get(id)?.title)
        assertEquals(2L, graph.profiles.listForManagement(now).single().useCount)
    }

    @Test fun clockOnlyExpirationRefreshesTheEffectiveSet() = runBlocking {
        val first = graph.analyzeNotification(request("initial"), coordinator {
            """{"action":"create","confidence":0.9,"reason":"soon","title":"Expiring event","due_text":"${ScheduleTime.iso(now + 1000)}"}"""
        }).single()
        var attempts = 0
        val id = graph.analyzeNotification(request("notice"), coordinator { prompt ->
            val effective = section(prompt, AnalysisPrompt.EFFECTIVE_SECTION)
            if (++attempts == 1) {
                assertEquals(first, effective.getJSONObject(0).getLong("id"))
                now += 1001
                create("Stale result", "Details")
            } else {
                assertEquals(0, effective.length())
                create("Fresh result", "Details")
            }
        }).single()
        assertEquals(2, attempts)
        assertEquals("Fresh result", graph.items.get(id)?.title)
        assertEquals(2L, count("item"))
    }

    @Test fun unchangedPromptDoesNotRetryForExposureCounterChanges() = runBlocking {
        val profile = graph.profiles.insert("Stable preference", 0.8, null, null, now)
        var calls = 0
        val id = graph.analyzeNotification(request("preference notice"), coordinator {
            ++calls
            graph.profiles.markUsed(profile, ++now)
            create("Stable result", "Details")
        }).single()
        assertEquals(1, calls)
        assertEquals("Stable result", graph.items.get(id)?.title)
        assertEquals(2L, graph.profiles.listForManagement(now).single().useCount)
    }

    private fun editContent(itemId: Long, content: String) {
        val item = checkNotNull(graph.items.get(itemId))
        graph.items.update(item.copy(content = content), now)
    }

    @Test fun ignoredDuplicateAndFailedWorkDoNotStopOrWriteSchedule() = runBlocking {
        val id = graph.analyzeNotification(request("first"), coordinator { create("Interview", "Details") }).single()
        withTimeout(10_000) {
            val failedModelStarted = CompletableDeferred<Unit>()
            val releaseFailure = CompletableDeferred<Unit>()
            val duplicateStarted = CompletableDeferred<Unit>()
            val owner = checkNotNull(currentCoroutineContext()[Job])
            val failure = graph.enqueueNotification(request("failure"), owner, coordinator {
                failedModelStarted.complete(Unit)
                releaseFailure.await()
                error("transport failed")
            })
            failedModelStarted.await()
            val duplicate = graph.enqueueNotification(request("duplicated"), owner, coordinator {
                duplicateStarted.complete(Unit)
                """{"action":"ignore","confidence":0.9,"reason":"same details"}"""
            })
            assertNull(withTimeoutOrNull(400) { duplicateStarted.await() })
            releaseFailure.complete(Unit)
            assertEquals("transport failed", runCatching { failure.await() }.exceptionOrNull()?.message)
            assertEquals(emptyList<Long>(), duplicate.await())
            assertTrue(duplicateStarted.isCompleted)
        }
        assertEquals(1L, count("event"))
        assertEquals(1L, count("item"))
        assertEquals(0L, count("draft"))
        assertEquals("Interview", graph.items.get(id)?.title)
    }

    @Test fun cancellingSubmissionDuringDatabaseClaimDoesNotLeaveRecoverableWork() = runBlocking {
        withTimeout(15_000) {
            val journal = graph.notificationProcessing
            val retryId = journal.enqueue(request("retry-claim"), now)
            journal.transition(retryId, NotificationProcessingStore.Status.FAILED, now)
            val owner = checkNotNull(coroutineContext[kotlinx.coroutines.Job])
            val calls = java.util.concurrent.atomic.AtomicInteger()
            val model = coordinator { calls.incrementAndGet(); create("Unexpected", "cancelled") }
            for (retry in listOf(false, true)) {
                val entered = CompletableDeferred<Unit>()
                val release = java.util.concurrent.CountDownLatch(1)
                // Pause the IO block before its synchronous SQLite write. The cancelled caller
                // cannot receive its return value even though the write will still commit.
                beforeClockRead = {
                    beforeClockRead = null
                    entered.complete(Unit)
                    check(release.await(5, java.util.concurrent.TimeUnit.SECONDS))
                }
                val submission = async(start = CoroutineStart.UNDISPATCHED) {
                    if (retry) graph.retryNotification(retryId, owner, model)
                    else graph.enqueueNotification(request("new-claim"), owner, model)
                }
                try {
                    entered.await()
                    submission.cancel()
                } finally {
                    release.countDown()
                    beforeClockRead = null
                }
                submission.join()
                val row = if (retry) requireNotNull(journal.get(retryId)) else
                    journal.listRecent().single { it.request.rawContent == "new-claim" }
                assertEquals(NotificationProcessingStore.Status.CANCELLED, row.status)
                assertEquals(0, row.attempt)
                assertTrue(journal.listRecoverable().isEmpty())
            }
            assertEquals(0, calls.get())
            assertEquals(0L, count("item"))
        }
    }

    @Test fun cancelDuringCommitSnapshotDoesNotWriteAndQueueContinues() = runBlocking {
        assertCancellationDuringSnapshot(initialRead = false)
    }

    @Test fun cancelDuringInitialSnapshotDoesNotCallModelAndQueueContinues() = runBlocking {
        assertCancellationDuringSnapshot(initialRead = true)
    }

    private suspend fun assertCancellationDuringSnapshot(initialRead: Boolean) = withTimeout(10_000) {
        val fact = graph.profiles.insert("Stable preference", 0.8, null, null, now)
        val entered = CompletableDeferred<Unit>()
        val release = java.util.concurrent.CountDownLatch(1)
        val ownerA = Job()
        val modelCallsA = java.util.concurrent.atomic.AtomicInteger()
        val blockClockInTransaction: () -> Unit = {
            beforeClockRead = null
            check(graph.helper.writableDatabase.inTransaction())
            entered.complete(Unit)
            check(release.await(5, java.util.concurrent.TimeUnit.SECONDS))
        }
        try {
            val a = graph.enqueueNotification(request("Cancel A preference"), ownerA, coordinator {
                modelCallsA.incrementAndGet()
                if (!initialRead) beforeClockRead = blockClockInTransaction
                create("Canceled A", "A details")
            }, beforeAttempt = {
                // Enqueue and markRunning also read the clock, before the planning transaction.
                if (initialRead) beforeClockRead = blockClockInTransaction
                true
            })
            entered.await()
            // Enqueuing B now persists it and must wait for A to release the SQLite lock.
            val b = async(start = CoroutineStart.UNDISPATCHED) {
                graph.analyzeNotification(request("Continue B preference"), coordinator {
                    create("Surviving B", "B details")
                })
            }
            ownerA.cancel()
            release.countDown()
            assertTrue(runCatching { a.await() }.exceptionOrNull() is kotlinx.coroutines.CancellationException)
            assertEquals("Surviving B", graph.items.get(b.await().single())?.title)
            assertEquals(if (initialRead) 0 else 1, modelCallsA.get())
            assertEquals(1L, count("item"))
            assertEquals(1L, count("event"))
            assertEquals(0L, count("draft"))
            assertEquals(1L, count("audit_log"))
            assertEquals(1L, count("change_transaction"))
            assertEquals(1L, graph.profiles.listForManagement(now).single { it.id == fact }.useCount)
        } finally {
            ownerA.cancel()
            beforeClockRead = null
            release.countDown()
        }
    }

    private fun update(eventId: Long, itemId: Long, title: String) =
        """{"action":"update","change_kind":"replace","target_event_id":$eventId,"target_item_id":$itemId,"confidence":0.9,"reason":"same interview","title":"$title"}"""

    private fun count(table: String, where: String = "1"): Long = graph.helper.readableDatabase
        .rawQuery("SELECT COUNT(*) FROM $table WHERE $where", null).use { it.moveToFirst(); it.getLong(0) }

    private fun section(prompt: String, label: String) = JSONArray(prompt.substringAfter(label).substringAfter('\n').substringBefore('\n'))

    private fun coordinator(reply: suspend (String) -> String) = AnalysisCoordinator(graph.items, graph.profiles, object : LlmClient {
        override suspend fun complete(system: String, user: String, timeoutMs: Long) = try {
            reply(user)
        } catch (failure: AssertionError) {
            // The queue forwards Exceptions to the waiting test. An Error would crash the runner.
            throw IllegalStateException("Notification model assertion failed", failure)
        }
    }, clock)

    private fun request(text: String) = AnalysisRequest(InputSource.NOTIFICATION, text, "test.app", "Sender", null)

    private fun create(title: String, content: String) =
        """{"action":"create","confidence":0.9,"reason":"new interview","title":"$title","content":"$content"}"""
}
