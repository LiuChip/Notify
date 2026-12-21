package com.example.qqaihelper.data

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlinx.coroutines.runBlocking

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class NotificationProcessingStoreTest {
    private lateinit var context: Context
    private lateinit var helper: ScheduleDbHelper
    private lateinit var store: NotificationProcessingStore

    @Before fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        context.deleteDatabase(DATABASE)
        helper = ScheduleDbHelper(context, DATABASE)
        helper.writableDatabase
        store = NotificationProcessingStore(helper)
    }

    @After fun tearDown() {
        helper.close()
        context.deleteDatabase(DATABASE)
    }

    @Test fun interruptedWorkIsMarkedForReviewAndRecordCanBeInspected() {
        val id = store.enqueue(request("synthetic notice"), NOW)
        store.transition(id, NotificationProcessingStore.Status.RUNNING, NOW + 1)
        store.markInterrupted(NOW + 2)

        val entry = requireNotNull(store.get(id))
        assertEquals(NotificationProcessingStore.Status.RECOVERABLE, entry.status)
        assertEquals("synthetic notice", entry.request.rawContent)
        assertEquals("synthetic.app", entry.request.sourceApp)
        assertEquals(1, store.listRecent().size)
    }

    @Test fun appColdStartMarksUnfinishedNotificationsForReviewWithoutReplayingThem() = runBlocking {
        context.deleteDatabase(ScheduleDbHelper.DATABASE_NAME)
        val graph = AppGraph(context, object : Clock {
            override fun now() = NOW + 100
        })
        try {
            val processing = graph.notificationProcessing
            val queued = processing.enqueue(request("queued notice"), NOW)
            val running = processing.enqueue(request("running notice"), NOW + 1)
            processing.markRunning(running, NOW + 2)
            val waitingModel = processing.enqueue(request("waiting model notice"), NOW + 3)
            processing.transition(waitingModel, NotificationProcessingStore.Status.WAITING_MODEL, NOW + 4)
            val awaitingConfirmation = processing.enqueue(request("draft notice"), NOW + 5)
            processing.transition(awaitingConfirmation, NotificationProcessingStore.Status.WAITING_CONFIRMATION, NOW + 6)
            val succeeded = processing.enqueue(request("committed notice"), NOW + 7)
            processing.transition(succeeded, NotificationProcessingStore.Status.SUCCEEDED, NOW + 8)

            graph.ensureColdStart()

            assertEquals(NotificationProcessingStore.Status.RECOVERABLE, requireNotNull(processing.get(queued)).status)
            assertEquals(NotificationProcessingStore.Status.RECOVERABLE, requireNotNull(processing.get(running)).status)
            assertEquals(NotificationProcessingStore.Status.RECOVERABLE, requireNotNull(processing.get(waitingModel)).status)
            assertEquals(NotificationProcessingStore.Status.WAITING_CONFIRMATION, requireNotNull(processing.get(awaitingConfirmation)).status)
            assertEquals(NotificationProcessingStore.Status.SUCCEEDED, requireNotNull(processing.get(succeeded)).status)
            assertEquals(1, requireNotNull(processing.get(running)).attempt)
            assertEquals(0, requireNotNull(processing.get(queued)).attempt)
        } finally {
            graph.close()
            context.deleteDatabase(ScheduleDbHelper.DATABASE_NAME)
        }
    }

    @Test fun committedDraftAndItemsAreStoredWithTheProcessingRecord() {
        val id = store.enqueue(request("synthetic notice"), NOW)
        val result = AnalysisResult(
            Decision(Action.CREATE, null, 0.4, "needs review", "Synthetic", null, ItemType.TASK, null, null),
            emptyList(),
            91L
        )
        val db = helper.writableDatabase
        db.inTransaction { store.markApplied(db, id, result, NOW + 1) }

        val entry = requireNotNull(store.get(id))
        assertEquals(NotificationProcessingStore.Status.WAITING_CONFIRMATION, entry.status)
        assertEquals(91L, entry.draftId)
        store.transition(id, NotificationProcessingStore.Status.CANCELLED, NOW + 2)
        assertEquals(NotificationProcessingStore.Status.WAITING_CONFIRMATION, requireNotNull(store.get(id)).status)
    }

    @Test fun retryClaimIsSingleUseAndFilteredRecordsDoNotKeepNotificationText() {
        val id = store.enqueue(request("retry safely"), NOW)
        store.transition(id, NotificationProcessingStore.Status.FAILED, NOW + 1, errorKind = "SyntheticFailure")
        val retry = requireNotNull(store.prepareRetry(id, NOW + 2))
        assertEquals(NotificationProcessingStore.Status.QUEUED, retry.status)
        assertNull(store.prepareRetry(id, NOW + 3))
        store.markRunning(id, NOW + 4)
        assertEquals(1, requireNotNull(store.get(id)).attempt)

        store.recordFiltered("synthetic.app", "sender", NOW + 5)
        val filtered = store.listRecent().first()
        assertEquals(NotificationProcessingStore.Status.FILTERED, filtered.status)
        assertEquals("", filtered.request.rawContent)
    }

    @Test fun retentionBoundsHistoryWithoutDeletingPendingWork() {
        val oldest = store.enqueue(request("oldest"), NOW)
        val pending = store.enqueue(request("pending"), NOW + 1)
        val newest = store.enqueue(request("newest"), NOW + 2)
        store.transition(oldest, NotificationProcessingStore.Status.FAILED, NOW + 3)
        store.transition(newest, NotificationProcessingStore.Status.FAILED, NOW + 4)
        store.cleanup(NOW + 5, retentionDays = 14, maxRecords = 1)

        assertNull(store.get(oldest))
        assertNull(store.get(newest))
        assertEquals(NotificationProcessingStore.Status.QUEUED, requireNotNull(store.get(pending)).status)
    }

    @Test fun queueOverflowIsRecordedAsFailureAndDoesNotGrowPendingWork() {
        repeat(NotificationProcessingStore.MAX_PENDING) { index ->
            store.enqueue(request("pending $index"), NOW + index)
        }
        val overflowId = store.enqueue(request("overflow"), NOW + 1_000)

        val overflow = requireNotNull(store.get(overflowId))
        assertEquals(NotificationProcessingStore.Status.FAILED, overflow.status)
        assertEquals("QueueFull", overflow.errorKind)
        assertEquals(NotificationProcessingStore.MAX_PENDING + 1, store.listRecent().size)
    }

    private fun request(content: String) = AnalysisRequest(
        InputSource.NOTIFICATION, content, "synthetic.app", "sender", null
    )

    companion object {
        private const val DATABASE = "notification-processing-test.db"
        private const val NOW = 1_800_000_000_000L
    }
}
