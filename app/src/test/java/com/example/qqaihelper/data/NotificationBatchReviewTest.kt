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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class NotificationBatchReviewTest {
    private lateinit var context: Context
    private lateinit var helper: ScheduleDbHelper
    private lateinit var drafts: DraftRepository
    private lateinit var processing: NotificationProcessingStore

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        context.deleteDatabase(DATABASE)
        helper = ScheduleDbHelper(context, DATABASE)
        helper.writableDatabase
        drafts = DraftRepository(helper)
        processing = NotificationProcessingStore(helper)
    }

    @After
    fun tearDown() {
        helper.close()
        context.deleteDatabase(DATABASE)
    }

    @Test
    fun reviewingCandidatesUpdatesTheGroupUntilTheLastDraftIsHandled() {
        val request = AnalysisRequest(InputSource.NOTIFICATION, "Two plans", "chat.app", "Morgan", null)
        val group = processing.enqueue(request, NOW)
        processing.markRunning(group, NOW + 1)
        val first = drafts.insertDraft("NOTIFICATION", request.rawContent, proposal("First"), "review", NOW + 1)
        val second = drafts.insertDraft("NOTIFICATION", request.rawContent, proposal("Second"), "review", NOW + 1)
        drafts.linkNotificationDraft(first, group, index = 0, count = 2)
        drafts.linkNotificationDraft(second, group, index = 1, count = 2)
        val initial = AnalysisResult(
            Decision(Action.CREATE, null, 0.5, "review", "First", null, ItemType.TASK, null, null),
            emptyList(), first
        )
        val db = helper.writableDatabase
        db.inTransaction { processing.markApplied(db, group, initial, NOW + 1, candidateCount = 2) }

        assertEquals(first, processing.get(group)?.draftId)
        assertEquals(2, processing.get(group)?.candidateCount)
        assertEquals(true, drafts.hasRecentBatch(request, NOW + 2))
        assertEquals(false, drafts.hasRecentBatch(request, NOW + 2, excludingProcessingId = group))
        assertEquals(501L, drafts.applyPending(first, NOW + 2) { 501L })

        val afterAccept = requireNotNull(processing.get(group))
        assertEquals(NotificationProcessingStore.Status.WAITING_CONFIRMATION, afterAccept.status)
        assertEquals(listOf(501L), afterAccept.itemIds)
        assertEquals(second, afterAccept.draftId)

        drafts.rejectPending(second, NOW + 3)
        val afterReject = requireNotNull(processing.get(group))
        assertEquals(NotificationProcessingStore.Status.SUCCEEDED, afterReject.status)
        assertEquals(listOf(501L), afterReject.itemIds)
        assertNull(afterReject.draftId)
        assertEquals(2, afterReject.candidateCount)
    }

    @Test
    fun singleCandidateRecordsDoNotTriggerBatchDuplicateSuppression() {
        val request = AnalysisRequest(InputSource.NOTIFICATION, "One plan", "chat.app", "Morgan", null)
        val id = processing.enqueue(request, NOW)
        processing.markRunning(id, NOW + 1)
        val result = AnalysisResult(
            Decision(Action.CREATE, null, 0.9, "one", "First", null, ItemType.TASK, null, null),
            listOf(901L), null
        )
        val db = helper.writableDatabase
        db.inTransaction { processing.markApplied(db, id, result, NOW + 1, candidateCount = 1) }

        assertEquals(false, drafts.hasRecentBatch(request, NOW + 2))
    }

    private fun proposal(title: String) =
        """{"action":"create","confidence":0.5,"reason":"review","title":"$title","type":"task"}"""

    private companion object {
        const val DATABASE = "notification-batch-review-test.db"
        const val NOW = 1_800_000_000_000L
    }
}
