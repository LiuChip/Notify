package com.example.qqaihelper.agent

import android.content.ContentValues
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.example.qqaihelper.data.ScheduleDbHelper
import com.example.qqaihelper.data.ScheduleRevision
import com.example.qqaihelper.reminder.ReminderStore
import kotlinx.coroutines.CancellationException
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ChangeTransactionStoreTest {
    private lateinit var context: Context
    private lateinit var helper: ScheduleDbHelper
    private lateinit var store: ChangeTransactionStore

    @Before fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        context.deleteDatabase("transaction-test.db")
        helper = ScheduleDbHelper(context, "transaction-test.db")
        store = ChangeTransactionStore(helper)
    }

    @After fun tearDown() { helper.close(); context.deleteDatabase("transaction-test.db") }

    private fun applyAndCapture(tid: String, authorization: ChangeTransactionStore.ApplyAuthorization): ChangeTransactionStore.UndoAuthorization {
        assertEquals(ChangeTransactionStore.Status.APPLIED, store.apply(tid, authorization).status)
        return store.consumeUndoAuthorization()!!
    }
    private fun rollback(tid: String, token: ChangeTransactionStore.UndoAuthorization) = store.rollbackApplied(token)

    private fun confirmed(tid: String): ChangeTransactionStore.ApplyAuthorization {
        val preview = store.preview(tid)
        return store.confirmPreview(tid, preview.snapshot)
    }

    private fun group(title: String): Long = helper.writableDatabase.insertOrThrow("event", null, ContentValues().apply {
        put("title", title)
        put("created_at", createdAt)
    })

    private fun staged(tid: String): List<JSONObject> = helper.readableDatabase.rawQuery(
        "SELECT seq,forward_args FROM change_operation WHERE transaction_id=? ORDER BY seq", arrayOf(tid),
    ).use { cursor ->
        buildList {
            while (cursor.moveToNext()) {
                assertEquals(size + 1, cursor.getInt(0))
                add(JSONObject(cursor.getString(1)))
            }
        }
    }

    @Test fun publishChecksCurrentRevisionAndCancellationInTheSameTransaction() {
        val db = helper.writableDatabase
        val originalVersion = ScheduleRevision.read(db)
        val tid = store.begin()
        val item = insertTask("Homework")
        store.record(tid, ChangeOperation.SoftDelete(item, createdAt))
        assertNull(store.previewIfCurrent(tid, originalVersion) { error("Published stale calendar") })
        val latest = ScheduleRevision.read(db)
        assertThrows(CancellationException::class.java) {
            store.previewIfCurrent(tid, latest) { false }
        }
        val preview = requireNotNull(store.previewIfCurrent(tid, latest) {
            assertTrue(db.inTransaction())
            true
        })
        assertEquals(setOf(1), store.selectableIndices(preview))
        assertEquals(latest, ScheduleRevision.read(db))
        assertEquals(ChangeTransactionStore.Status.PROPOSED, store.status(tid))
    }

    @Test fun selectionCommitsOnlyNeededGroupAndMovesAndCanUndoAfterReopening() {
        val db = helper.writableDatabase
        val skipped = insertTask("Skipped")
        val first = insertTask("First")
        val second = insertTask("Second")
        val tid = store.begin()
        val unused = store.record(tid, ChangeOperation.CreateEvent("Unused", createdAt))
        store.record(tid, ChangeOperation.Attach(skipped, unused))
        val shared = store.record(tid, ChangeOperation.CreateEvent("Course", createdAt))
        store.record(tid, ChangeOperation.Attach(first, shared))
        store.record(tid, ChangeOperation.Attach(second, shared))
        val preview = store.preview(tid)
        assertEquals(setOf(2, 4, 5), store.selectableIndices(preview))
        db.execSQL("UPDATE item SET title='Edited' WHERE id=?", arrayOf(skipped))
        assertEquals(setOf(2), store.conflictingIndices(preview))
        assertEquals(setOf(2), assertThrows(SelectionConflict::class.java) {
            store.confirmPreview(tid, preview.snapshot, setOf(2, 4, 5))
        }.indices)
        val approval = store.confirmPreview(tid, preview.snapshot, setOf(5, 4))
        db.execSQL("UPDATE item SET updated_at=? WHERE id=?", arrayOf(createdAt, first))
        val token = applyAndCapture(tid, approval)
        assertEquals(setOf(first, second), recoveryItemIds())
        val applied = staged(tid)
        assertEquals(listOf("CreateEvent", "Attach", "Attach"), applied.map { it.getString("kind") })
        assertEquals(listOf(first, second), applied.drop(1).map { it.getLong("itemId") })
        assertTrue(applied.drop(1).all { it.getString("eventRef") == "$tid:1" })
        assertEquals("Course", db.compileStatement("SELECT group_concat(title) FROM event").simpleQueryForString())
        assertEquals(2L, db.compileStatement("SELECT count(*) FROM item WHERE event_id IS NOT NULL").simpleQueryForLong())
        assertThrows(IllegalArgumentException::class.java) { store.apply(tid, approval) }
        val reopened = ChangeTransactionStore(helper)
        val resumed = requireNotNull(reopened.resumeUndoAuthorization(tid, token.token))
        assertEquals(ChangeTransactionStore.Status.ROLLED_BACK, reopened.rollbackApplied(resumed).status)
        assertEquals(0L, db.compileStatement("SELECT count(*) FROM event").simpleQueryForLong())
        assertEquals(0L, db.compileStatement("SELECT count(*) FROM item WHERE event_id IS NOT NULL").simpleQueryForLong())
        assertEquals("Edited", db.compileStatement("SELECT title FROM item WHERE id=$skipped").simpleQueryForString())
        assertEquals(createdAt, db.compileStatement("SELECT updated_at FROM item WHERE id=$first").simpleQueryForString())
    }

    @Test fun selectedDestinationChangedAfterConfirmationLeavesPreviewAvailableForRetry() {
        val db = helper.writableDatabase
        val destination = group("Destination")
        val original = insertTask("Original")
        val other = insertTask("Other")
        val tid = store.begin()
        store.record(tid, ChangeOperation.Attach(original, EventRef(destination.toString())))
        store.record(tid, ChangeOperation.SoftDelete(other, createdAt))
        val preview = store.preview(tid)
        val approval = store.confirmPreview(tid, preview.snapshot, setOf(1, 2))
        db.execSQL("UPDATE event SET title='Renamed' WHERE id=?", arrayOf(destination))
        assertEquals(setOf(1), assertThrows(SelectionConflict::class.java) {
            store.apply(tid, approval)
        }.indices)
        assertEquals(ChangeTransactionStore.Status.PROPOSED, store.status(tid))
        assertEquals(2, staged(tid).size)
        val retry = store.confirmPreview(tid, preview.snapshot, setOf(2))
        assertEquals(setOf(other), store.apply(tid, retry).affectedItemIds)
        assertEquals("SoftDelete", staged(tid).single().getString("kind"))
        assertEquals(0L, db.compileStatement("SELECT count(*) FROM item WHERE event_id IS NOT NULL").simpleQueryForLong())
        db.execSQL("UPDATE item SET title='Later' WHERE id=?", arrayOf(other))
        assertEquals(ChangeTransactionStore.Status.STALE, store.rollbackApplied(store.consumeUndoAuthorization()!!).status)
    }

    @Test fun selectedPythonRequestBindsOriginalOperationsAndOnlySelectedRowSnapshots() {
        val source = group("Original")
        val target = group("Target")
        val kept = insertTask("Kept", source)
        val skipped = insertTask("Skipped")
        val tid = store.begin()
        store.record(tid, ChangeOperation.Attach(kept, EventRef(target.toString())))
        store.record(tid, ChangeOperation.SoftDelete(skipped, createdAt))
        val stagedGroup = store.record(tid, ChangeOperation.CreateEvent("New", createdAt))
        store.record(tid, ChangeOperation.CreateItem("Draft", stagedGroup, futureDue, createdAt))
        val preview = store.preview(tid)
        val approval = store.confirmPreview(tid, preview.snapshot, setOf(4, 1))
        helper.writableDatabase.execSQL("DELETE FROM item WHERE id=?", arrayOf(skipped))
        val payload = store.preparePythonCommit(tid, approval, createdAt).payload
        assertEquals("[1,3,4]", payload.getJSONArray("selected_indices").toString())
        assertEquals(4, payload.getJSONArray("operations").length())
        val rows = payload.getJSONObject("rows")
        assertTrue(rows.has("event:$source") && rows.has("event:$target") && rows.has("item:$kept"))
        assertFalse(rows.has("item:$skipped"))
        assertEquals(4, staged(tid).size)
        assertThrows(IllegalArgumentException::class.java) { store.preparePythonCommit(tid, approval, createdAt) }
    }

    @Test fun failedPartialCommitRestoresAllOriginalStagingAndRejectsConsumedApproval() {
        val tid = store.begin()
        store.record(tid, ChangeOperation.CreateEvent("Standalone", createdAt))
        val group = store.record(tid, ChangeOperation.CreateEvent("Proposed", createdAt))
        store.record(tid, ChangeOperation.CreateItem("Draft", group, futureDue, createdAt))
        val preview = store.preview(tid)
        assertEquals(setOf(1, 3), store.selectableIndices(preview))
        for (invalid in listOf(emptySet(), setOf(2), setOf(0, 3), setOf(4))) {
            assertThrows(IllegalArgumentException::class.java) { store.confirmPreview(tid, preview.snapshot, invalid) }
        }
        val approval = store.confirmPreview(tid, preview.snapshot, setOf(3))
        assertThrows(IllegalStateException::class.java) { store.apply(tid, approval) { error("Vault unavailable") } }
        assertThrows(IllegalArgumentException::class.java) { store.apply(tid, approval) }
        assertEquals("$tid:2", staged(tid)[2].getString("eventRef"))
        assertEquals(0L, helper.readableDatabase.compileStatement("SELECT count(*) FROM event").simpleQueryForLong())
        // The queue table itself is created lazily and rolls back with the first failed write.
        assertFalse(com.example.qqaihelper.reminder.ReminderRecoveryStore.hasPending(helper.readableDatabase))
        val token = applyAndCapture(tid, store.confirmPreview(tid, preview.snapshot, setOf(3)))
        assertEquals("$tid:1", staged(tid)[1].getString("eventRef"))
        assertEquals(ChangeTransactionStore.Status.ROLLED_BACK, store.rollbackApplied(token).status)
    }

    @Test fun sameGroupMovesAndSameTitleRenamesAreNotSelectable() {
        val existing = group("Existing")
        val grouped = insertTask("Grouped", existing)
        val ungrouped = insertTask("Ungrouped")
        val tid = store.begin()
        store.record(tid, ChangeOperation.Attach(grouped, EventRef(existing.toString())))
        store.record(tid, ChangeOperation.Attach(ungrouped, null))
        store.record(tid, ChangeOperation.RenameEvent(existing, "Existing"))
        val preview = store.preview(tid)
        assertEquals(3, preview.changes.size)
        assertTrue(store.selectableIndices(preview).isEmpty())
        assertThrows(IllegalArgumentException::class.java) { store.confirmPreview(tid, preview.snapshot, setOf(1)) }
        assertEquals(ChangeTransactionStore.Status.ROLLED_BACK, store.rollback(tid))
    }

    @Test fun changedExplicitRemindersBlockOnlyOperationsThatWouldSuspendThem() {
        val db = helper.writableDatabase
        val item = insertTask("Homework")
        val other = insertTask("Other")
        val destination = group("Course")
        val tid = store.begin()
        store.record(tid, ChangeOperation.Attach(item, EventRef(destination.toString())))
        store.record(tid, ChangeOperation.SoftDelete(item, createdAt))
        store.record(tid, ChangeOperation.MergeItem(listOf(item, other), "Merged", futureDue, createdAt))
        val preview = store.preview(tid)
        val approval = store.confirmPreview(tid, preview.snapshot, setOf(2))
        val alarm = ReminderStore.create(db, item, ReminderStore.Spec(futureDue, "Bring notes"))
        assertEquals(setOf(2), assertThrows(SelectionConflict::class.java) {
            store.preparePythonCommit(tid, approval, createdAt)
        }.indices)
        assertEquals(setOf(2, 3), store.conflictingIndices(preview))
        assertEquals(setOf(item), store.apply(tid, store.confirmPreview(tid, preview.snapshot, setOf(1))).affectedItemIds)
        assertEquals("Bring notes", ReminderStore.get(db, alarm)?.label)
        assertEquals("scheduled", ReminderStore.get(db, alarm)?.status)
    }

    @Test fun pythonCommitRequestUsesAuthorizedRawOperationsAndOneTimeToken() {
        val tid = store.begin()
        store.record(tid, ChangeOperation.CreateEvent("Candidate", createdAt = "2026-01-01T00:00:00.000Z"))
        val authorization = confirmed(tid)
        val raw = helper.readableDatabase.rawQuery(
            "SELECT forward_args FROM change_operation WHERE transaction_id=?", arrayOf(tid)
        ).use { it.moveToFirst(); it.getString(0) }
        val request = store.preparePythonCommit(tid, authorization, "2026-01-01T00:00:00.000Z")
        assertEquals(tid, request.undo.transactionId)
        assertEquals(tid, request.payload.getString("transaction_id"))
        assertEquals(raw, request.payload.getJSONArray("operations").getString(0))
        assertTrue(request.payload.getString("undo_hash").matches(Regex("[0-9a-f]{64}")))
        assertFalse(request.payload.toString().contains(request.undo.token))
        assertThrows(IllegalArgumentException::class.java) {
            store.preparePythonCommit(tid, authorization, "2026-01-01T00:00:00.000Z")
        }
        assertEquals(0, helper.readableDatabase.rawQuery("SELECT COUNT(*) FROM event", null)
            .use { it.moveToFirst(); it.getInt(0) })
    }

    @Test fun proposalIsInvisibleUntilConfirmedAndRollbackRestoresRows() {
        val db = helper.writableDatabase
        val before = db.rawQuery("SELECT COUNT(*) FROM event", null).use { it.moveToFirst(); it.getInt(0) }
        val tid = store.begin()
        store.record(tid, ChangeOperation.CreateEvent("Candidate", createdAt = "2026-01-01T00:00:00.000Z"))
        assertEquals(before, db.rawQuery("SELECT COUNT(*) FROM event", null).use { it.moveToFirst(); it.getInt(0) })
        assertEquals(1, store.preview(tid).changes.size)
        assertEquals(ChangeTransactionStore.Status.ROLLED_BACK, store.rollback(tid))
        assertEquals(before, db.rawQuery("SELECT COUNT(*) FROM event", null).use { it.moveToFirst(); it.getInt(0) })
    }

    @Test fun confirmedApplyIsAtomicAndRollbackIsOptimistic() {
        val tid = store.begin()
        store.record(tid, ChangeOperation.CreateEvent("Applied", createdAt = "2026-01-01T00:00:00.000Z"))
        val authorization = confirmed(tid)
        val undoToken = applyAndCapture(tid, authorization)
        val id = helper.readableDatabase.rawQuery("SELECT id FROM event WHERE title=?", arrayOf("Applied")).use { it.moveToFirst(); it.getLong(0) }
        helper.writableDatabase.execSQL("UPDATE event SET title='Manual edit' WHERE id=?", arrayOf(id))
        assertEquals(ChangeTransactionStore.Status.STALE, rollback(tid, undoToken).status)
        assertEquals("Manual edit", helper.readableDatabase.rawQuery("SELECT title FROM event WHERE id=?", arrayOf(id.toString())).use { it.moveToFirst(); it.getString(0) })
    }

    @Test fun stagingAfterConfirmationInvalidatesOldAuthorization() {
        val tid = store.begin()
        store.record(tid, ChangeOperation.CreateEvent("First", createdAt = "2026-01-01T00:00:00.000Z"))
        val authorization = confirmed(tid)
        store.record(tid, ChangeOperation.CreateEvent("Second", createdAt = "2026-01-01T00:00:00.000Z"))
        try {
            store.apply(tid, authorization)
            fail("Expected stale preview authorization to be refused")
        } catch (_: IllegalArgumentException) { }
        assertEquals(0, helper.readableDatabase.rawQuery("SELECT COUNT(*) FROM event", null).use { it.moveToFirst(); it.getInt(0) })
    }

    @Test fun cancellingOneHundredStagedMovesPreservesAllScheduleRows() {
        val db = helper.writableDatabase
        val eventId = db.compileStatement("INSERT INTO event(title,created_at) VALUES('Destination','2026-01-01T00:00:00.000Z')").use { it.executeInsert() }
        val ids = db.compileStatement("INSERT INTO item(title,type,due,created_at) VALUES(?,'memo','2099-01-01T00:00:00.000Z','2026-01-01T00:00:00.000Z')").use { insert ->
            List(100) { index ->
                insert.bindString(1, "Item $index")
                insert.executeInsert()
            }
        }
        fun rows(table: String) = db.rawQuery("SELECT * FROM $table ORDER BY id", null).use { cursor ->
            buildList { while (cursor.moveToNext()) add(List(cursor.columnCount) { cursor.getString(it) }) }
        }
        val eventsBefore = rows("event")
        val itemsBefore = rows("item")
        val tid = store.begin()
        ids.forEach { store.record(tid, ChangeOperation.Attach(it, EventRef(eventId.toString()))) }
        assertEquals(100, store.preview(tid).changes.size)
        assertEquals(itemsBefore, rows("item"))
        assertEquals(ChangeTransactionStore.Status.ROLLED_BACK, store.rollback(tid))
        assertEquals(eventsBefore, rows("event"))
        assertEquals(itemsBefore, rows("item"))
    }

    @Test fun previewDisplaysDestinationAndNewEventTitle() {
        val db = helper.writableDatabase
        val eventId = db.compileStatement("INSERT INTO event(title,created_at) VALUES('Travel','2026-01-01T00:00:00.000Z')").executeInsert()
        val itemId = db.compileStatement("INSERT INTO item(title,type,due,created_at) VALUES('Ticket','memo','2099-01-01T00:00:00.000Z','2026-01-01T00:00:00.000Z')").executeInsert()
        val tid = store.begin()
        store.record(tid, ChangeOperation.Attach(itemId, EventRef(eventId.toString())))
        store.record(tid, ChangeOperation.RenameEvent(eventId, "Summer trip"))
        val changes = store.preview(tid).changes
        assertTrue(changes[0].description.contains("Ticket"))
        assertTrue(changes[0].description.contains("Travel"))
        assertTrue(changes[1].description.contains("Travel"))
        assertTrue(changes[1].description.contains("Summer trip"))
    }

    @Test fun typedItemOperationsCanUseStagedEventIds() {
        val tid = store.begin()
        val event = store.record(tid, ChangeOperation.CreateEvent("E", createdAt = "2026-01-01T00:00:00.000Z"))
        store.record(tid, ChangeOperation.CreateItem(title = "I", eventRef = event, due = "2027-01-01T00:00:00.000Z", createdAt = "2026-01-01T00:00:00.000Z"))
        val preview = store.preview(tid)
        assertEquals(2, preview.changes.size)
        assertFalse(preview.changes.any { it.description.contains("SQL", ignoreCase = true) })
    }

    @Test fun applyingNewTaskRecordsReminderAndRecoveryTogether() {
        val tid = store.begin()
        store.record(tid, ChangeOperation.CreateItem("New task", null, futureDue, createdAt))
        val result = store.apply(tid, confirmed(tid))

        assertEquals(ChangeTransactionStore.Status.APPLIED, result.status)
        val id = result.affectedItemIds.single()
        assertEquals(setOf(id), recoveryItemIds())
        assertEquals(futureDue, reminderTrigger(id))
    }

    @Test fun undoMergeRecreatesRemindersForRestoredSourceTasks() {
        val a = insertTask("First task")
        val b = insertTask("Second task")
        val tid = store.begin()
        store.record(tid, ChangeOperation.MergeItem(listOf(a, b), "Merged memo", futureDue, createdAt))
        val undo = applyAndCapture(tid, confirmed(tid))
        val mergedId = helper.readableDatabase.rawQuery("SELECT id FROM item WHERE title='Merged memo'", null)
            .use { assertTrue(it.moveToFirst()); it.getLong(0) }
        helper.writableDatabase.delete("reminder_recovery", null, null)

        val result = store.rollbackApplied(undo)

        assertEquals(ChangeTransactionStore.Status.ROLLED_BACK, result.status)
        assertEquals(setOf(a, b, mergedId), result.affectedItemIds)
        assertEquals(result.affectedItemIds, recoveryItemIds())
        assertEquals(futureDue, reminderTrigger(a))
        assertEquals(futureDue, reminderTrigger(b))
        assertNull(reminderTrigger(mergedId))
    }

    @Test fun undoEventChangeReconcilesUnchangedTaskChildren() {
        val db = helper.writableDatabase
        val eventId = db.insertOrThrow("event", null, ContentValues().apply {
            put("title", "Original title")
            put("created_at", createdAt)
        })
        val child = insertTask("Child task", eventId)
        val tid = store.begin()
        store.record(tid, ChangeOperation.RenameEvent(eventId, "New title"))
        val undo = applyAndCapture(tid, confirmed(tid))
        db.delete("reminder_recovery", null, null)
        db.delete("reminder", "item_id=?", arrayOf(child.toString()))

        val result = store.rollbackApplied(undo)

        assertEquals(ChangeTransactionStore.Status.ROLLED_BACK, result.status)
        assertEquals(setOf(child), result.affectedItemIds)
        assertEquals(setOf(child), recoveryItemIds())
        assertEquals(futureDue, reminderTrigger(child))
    }

    private val createdAt = "2026-01-01T00:00:00.000Z"
    private val futureDue = "2099-01-01T00:00:00.000Z"

    private fun insertTask(title: String, eventId: Long? = null): Long =
        helper.writableDatabase.insertOrThrow("item", null, ContentValues().apply {
            put("title", title)
            put("type", "task")
            put("due", futureDue)
            put("due_at", futureDue)
            put("created_at", createdAt)
            put("event_id", eventId)
        })

    private fun recoveryItemIds(): Set<Long> =
        helper.readableDatabase.rawQuery("SELECT item_id FROM reminder_recovery", null).use { cursor ->
            buildSet { while (cursor.moveToNext()) add(cursor.getLong(0)) }
        }

    private fun reminderTrigger(itemId: Long): String? = helper.readableDatabase.rawQuery(
        "SELECT trigger_at FROM reminder WHERE item_id=? AND status='scheduled'", arrayOf(itemId.toString())
    ).use { if (it.moveToFirst()) it.getString(0) else null }

    @Test fun appliedAttachCanBeRolledBackAndRejectsConcurrentEdit() {
        val db = helper.writableDatabase
        val eventId = db.compileStatement("INSERT INTO event(title,status,created_at) VALUES('E','active','2026-01-01T00:00:00.000Z')").executeInsert()
        val itemId = db.compileStatement("INSERT INTO item(title,type,due,created_at) VALUES('I','memo','2027-01-01T00:00:00.000Z','2026-01-01T00:00:00.000Z')").executeInsert()
        val tid = store.begin()
        store.record(tid, ChangeOperation.Attach(itemId, EventRef(eventId.toString())))
        val undoToken = applyAndCapture(tid, confirmed(tid))
        db.execSQL("UPDATE item SET title='Manual' WHERE id=?", arrayOf(itemId))
        assertEquals(ChangeTransactionStore.Status.STALE, rollback(tid, undoToken).status)
        assertEquals("Manual", db.rawQuery("SELECT title FROM item WHERE id=?", arrayOf(itemId.toString())).use { it.moveToFirst(); it.getString(0) })
    }

    @Test fun appliedCreateCanBeRolledBackAndIsIdempotent() {
        val tid = store.begin()
        store.record(tid, ChangeOperation.CreateEvent("Undo", createdAt = "2026-01-01T00:00:00.000Z"))
        val authorization = confirmed(tid)
        assertEquals(ChangeTransactionStore.Status.APPLIED, store.apply(tid, authorization).status)
        val undo = store.consumeUndoAuthorization()!!
        val resumed = ChangeTransactionStore(helper).resumeUndoAuthorization(undo.transactionId,undo.token)!!
        assertEquals(ChangeTransactionStore.Status.ROLLED_BACK, store.rollbackApplied(resumed).status)
        assertEquals(ChangeTransactionStore.Status.STALE, store.rollbackApplied(resumed).status)
        assertEquals(0, helper.readableDatabase.rawQuery("SELECT COUNT(*) FROM event WHERE title='Undo'", null).use { it.moveToFirst(); it.getInt(0) })
    }

    @Test fun attachToStagedEventCanBeReversed() {
        val db = helper.writableDatabase
        val itemId = db.compileStatement("INSERT INTO item(title,type,due,created_at) VALUES('I','memo','2027-01-01T00:00:00.000Z','2026-01-01T00:00:00.000Z')").executeInsert()
        val tid = store.begin()
        val staged = store.record(tid, ChangeOperation.CreateEvent("Staged", createdAt = "2026-01-01T00:00:00.000Z"))!!
        store.record(tid, ChangeOperation.Attach(itemId, staged))
        val undoToken = applyAndCapture(tid, confirmed(tid))
        assertEquals(ChangeTransactionStore.Status.ROLLED_BACK, rollback(tid, undoToken).status)
        assertNull(db.rawQuery("SELECT event_id FROM item WHERE id=?", arrayOf(itemId.toString())).use { it.moveToFirst(); if (it.isNull(0)) null else it.getLong(0) })
    }

    @Test fun undoRestoresEventStatusAndNullCategoryAfterLastChildDelete() {
        val db=helper.writableDatabase
        val eventId=db.insertOrThrow("event",null,ContentValues().apply { put("title","Trip"); putNull("category"); put("status","active"); put("created_at","2026-01-01T00:00:00.000Z") })
        val itemId=db.insertOrThrow("item",null,ContentValues().apply { put("event_id",eventId); put("type","task"); put("title","Pack"); put("due","2027-01-01T00:00:00.000Z"); put("created_at","2026-01-01T00:00:00.000Z") })
        val tid=store.begin()
        store.record(tid,ChangeOperation.SoftDelete(itemId,"2026-01-02T00:00:00.000Z"))
        val token=confirmed(tid)
        assertEquals(ChangeTransactionStore.Status.APPLIED,store.apply(tid,token).status)
        assertEquals("archived",db.rawQuery("SELECT status FROM event WHERE id=?",arrayOf(eventId.toString())).use{it.moveToFirst();it.getString(0)})
        val undoToken = store.consumeUndoAuthorization()!!
        assertEquals(ChangeTransactionStore.Status.ROLLED_BACK,store.rollbackApplied(undoToken).status)
        db.rawQuery("SELECT status,category FROM event WHERE id=?",arrayOf(eventId.toString())).use { assertTrue(it.moveToFirst()); assertEquals("active",it.getString(0)); assertTrue(it.isNull(1)) }
        assertTrue(db.rawQuery("SELECT deleted_at FROM item WHERE id=?",arrayOf(itemId.toString())).use{it.moveToFirst();it.isNull(0)})
    }

    @Test fun eventSnapshotDetectsConcurrentArchiveMetadataEdits() {
        val db = helper.writableDatabase
        val eventId = db.compileStatement("INSERT INTO event(title,status,created_at) VALUES('E','active','2026-01-01T00:00:00.000Z')").executeInsert()
        val itemId = db.compileStatement("INSERT INTO item(title,type,due,created_at,event_id) VALUES('I','memo','2027-01-01T00:00:00.000Z','2026-01-01T00:00:00.000Z',?)").apply { bindLong(1,eventId) }.executeInsert()
        val tid=store.begin(); store.record(tid,ChangeOperation.Attach(itemId,null))
        val undoToken = applyAndCapture(tid,confirmed(tid))
        db.execSQL("UPDATE event SET status='archived' WHERE id=?",arrayOf(eventId))
        assertEquals(ChangeTransactionStore.Status.STALE,rollback(tid,undoToken).status)
        assertEquals("archived",db.rawQuery("SELECT status FROM event WHERE id=?",arrayOf(eventId.toString())).use{it.moveToFirst();it.getString(0)})
    }

    @Test fun mergeAndDeleteHaveReversibleSnapshots() {
        val db=helper.writableDatabase
        val a=db.compileStatement("INSERT INTO item(title,type,due,created_at) VALUES('A','memo','2027-01-01T00:00:00.000Z','2026-01-01T00:00:00.000Z')").executeInsert()
        val b=db.compileStatement("INSERT INTO item(title,type,due,created_at) VALUES('B','memo','2027-01-01T00:00:00.000Z','2026-01-01T00:00:00.000Z')").executeInsert()
        val tid=store.begin(); store.record(tid,ChangeOperation.SoftDelete(a,"2026-02-01T00:00:00.000Z")); store.record(tid,ChangeOperation.MergeItem(listOf(b),"Combined","2027-01-02T00:00:00.000Z","2026-02-01T00:00:00.000Z"))
        val undoToken=applyAndCapture(tid,confirmed(tid))
        assertEquals(ChangeTransactionStore.Status.ROLLED_BACK,rollback(tid,undoToken).status)
        assertNull(db.rawQuery("SELECT deleted_at FROM item WHERE id=?",arrayOf(a.toString())).use{it.moveToFirst();if(it.isNull(0))null else it.getString(0)})
        assertNull(db.rawQuery("SELECT merged_into FROM item WHERE id=?",arrayOf(b.toString())).use{it.moveToFirst();if(it.isNull(0))null else it.getLong(0)})
    }

    @Test fun composedOperationsOnOneItemRollbackToOriginalSnapshot() {
        val db=helper.writableDatabase
        val eventId=db.compileStatement("INSERT INTO event(title,status,created_at) VALUES('E','active','2026-01-01T00:00:00.000Z')").executeInsert()
        val itemId=db.compileStatement("INSERT INTO item(title,type,due,created_at) VALUES('I','memo','2027-01-01T00:00:00.000Z','2026-01-01T00:00:00.000Z')").executeInsert()
        val tid=store.begin()
        store.record(tid,ChangeOperation.Attach(itemId,EventRef(eventId.toString())))
        store.record(tid,ChangeOperation.SoftDelete(itemId,"2026-02-01T00:00:00.000Z"))
        val undoToken=applyAndCapture(tid,confirmed(tid))
        assertEquals(ChangeTransactionStore.Status.ROLLED_BACK,rollback(tid,undoToken).status)
        val row=db.rawQuery("SELECT event_id,deleted_at FROM item WHERE id=?",arrayOf(itemId.toString())).use{it.moveToFirst(); it.getString(0)+":"+(if(it.isNull(1))"null" else it.getString(1))}
        assertEquals("null:null",row)
    }

    @Test fun repeatedConfirmationInvalidatesEarlierAuthorization() {
        val tid = store.begin()
        store.record(tid, ChangeOperation.CreateEvent("A", createdAt = "2026-01-01T00:00:00.000Z"))
        val old = confirmed(tid)
        val latest = confirmed(tid)
        try { store.apply(tid, old); fail("older confirmation token must be rejected") } catch (_: IllegalArgumentException) { }
        assertEquals(ChangeTransactionStore.Status.APPLIED, store.apply(tid, latest).status)
        store.consumeUndoAuthorization()
    }

    @Test fun applyRejectsChangedOperationPayloadEvenWhenCountIsUnchanged() {
        val tid=store.begin(); store.record(tid,ChangeOperation.CreateEvent("Previewed",createdAt="2026-01-01T00:00:00.000Z"))
        val auth=confirmed(tid)
        helper.writableDatabase.execSQL("UPDATE change_operation SET forward_args=? WHERE transaction_id=? AND seq=1",arrayOf("{\"kind\":\"CreateEvent\",\"title\":\"Tampered\",\"createdAt\":\"2026-01-01T00:00:00.000Z\",\"category\":null}",tid))
        try { store.apply(tid,auth); fail("expected changed exact preview to be rejected") } catch(_:IllegalArgumentException) { }
        assertEquals(0,helper.readableDatabase.rawQuery("SELECT COUNT(*) FROM event",null).use{it.moveToFirst();it.getInt(0)})
    }

    @Test fun confirmationRequiresDisplayedPreviewAndRejectsStaleUiAndChangedProposal() {
        val tid = store.begin()
        store.record(tid, ChangeOperation.CreateEvent("A", createdAt = "2026-01-01T00:00:00.000Z"))
        val firstPreview = store.preview(tid)
        store.record(tid, ChangeOperation.CreateEvent("B", createdAt = "2026-01-01T00:00:00.000Z"))
        try { store.confirmPreview(tid, firstPreview.snapshot); fail("stale UI cannot confirm changed proposal") } catch (_: IllegalStateException) { }
        val secondPreview = store.preview(tid)
        val authorization = store.confirmPreview(tid, secondPreview.snapshot)
        assertEquals(ChangeTransactionStore.Status.APPLIED, store.apply(tid, authorization).status)
        assertEquals(2, helper.readableDatabase.rawQuery("SELECT COUNT(*) FROM event", null).use { it.moveToFirst(); it.getInt(0) })
        store.consumeUndoAuthorization()
    }

    @Test fun applyRejectsRowsChangedSincePreview() {
        val db=helper.writableDatabase
        val itemId=db.compileStatement("INSERT INTO item(title,type,due,created_at) VALUES('before','memo','2027-01-01T00:00:00.000Z','2026-01-01T00:00:00.000Z')").executeInsert()
        val tid=store.begin(); store.record(tid,ChangeOperation.SoftDelete(itemId,"2026-02-01T00:00:00.000Z")); val auth=confirmed(tid)
        db.execSQL("UPDATE item SET title='manual' WHERE id=?",arrayOf(itemId))
        try { store.apply(tid,auth); fail("expected stale baseline to be rejected") } catch(_:IllegalStateException) { }
        assertNull(db.rawQuery("SELECT deleted_at FROM item WHERE id=?",arrayOf(itemId.toString())).use{it.moveToFirst();if(it.isNull(0)) null else it.getString(0)})
    }

    @Test fun attachRejectsDestinationChangedAfterConfirmation() {
        val db = helper.writableDatabase
        val eventId = db.compileStatement("INSERT INTO event(title,created_at) VALUES('Destination','2026-01-01T00:00:00.000Z')").executeInsert()
        val itemId = db.compileStatement("INSERT INTO item(title,type,due,created_at) VALUES('Item','memo','2099-01-01T00:00:00.000Z','2026-01-01T00:00:00.000Z')").executeInsert()
        val tid = store.begin()
        store.record(tid, ChangeOperation.Attach(itemId, EventRef(eventId.toString())))
        val auth = confirmed(tid)
        db.execSQL("UPDATE event SET title='Renamed' WHERE id=?", arrayOf(eventId))
        try {
            store.apply(tid, auth)
            fail("Expected the changed destination to invalidate confirmation")
        } catch (_: IllegalStateException) { }
        db.rawQuery("SELECT event_id FROM item WHERE id=?", arrayOf(itemId.toString())).use {
            assertTrue(it.moveToFirst())
            assertTrue(it.isNull(0))
        }
    }

    @Test fun creatingAnotherStoreDoesNotRecoverLiveProposal() {
        val tid=store.begin(); store.record(tid,ChangeOperation.CreateEvent("Live",createdAt="2026-01-01T00:00:00.000Z"))
        val second=ChangeTransactionStore(helper)
        assertEquals(ChangeTransactionStore.Status.PROPOSED,second.status(tid))
    }

    @Test fun unknownAppliedTransactionCannotBeRolledBack() {
        val tid=store.begin(); store.record(tid,ChangeOperation.CreateEvent("Foreign",createdAt="2026-01-01T00:00:00.000Z")); val auth=confirmed(tid); store.apply(tid,auth)
        store.consumeUndoAuthorization()
        val other=ChangeTransactionStore(helper)
        assertEquals(ChangeTransactionStore.Status.STALE,other.rollbackApplied(ChangeTransactionStore.UndoAuthorization(tid,"not-the-token")).status)
        assertEquals("applied", helper.readableDatabase.rawQuery("SELECT status FROM change_transaction WHERE id=?", arrayOf(tid)).use { it.moveToFirst(); it.getString(0) })
        assertEquals(1,helper.readableDatabase.rawQuery("SELECT COUNT(*) FROM event WHERE title='Foreign'",null).use{it.moveToFirst();it.getInt(0)})
    }

    @Test fun anotherLiveStoreDoesNotRecoverProposalButNewLifecycleDoes() {
        val tid = store.begin()
        store.record(tid, ChangeOperation.CreateEvent("Interrupted", createdAt = "2026-01-01T00:00:00.000Z"))
        val liveStore = ChangeTransactionStore(helper)
        liveStore.recoverInterruptedProposals()
        assertEquals(ChangeTransactionStore.Status.PROPOSED, liveStore.status(tid))
        store.close()
        store = ChangeTransactionStore(helper)
        store.recoverInterruptedProposals()
        assertEquals(ChangeTransactionStore.Status.PROPOSED, store.status(tid))

        val unmarked = store.begin()
        helper.writableDatabase.execSQL("UPDATE change_transaction SET lifecycle_id=NULL WHERE id=?", arrayOf(unmarked))

        // Simulate a row left behind by an earlier app process.
        helper.writableDatabase.execSQL(
            "UPDATE change_transaction SET lifecycle_id=? WHERE id=?",
            arrayOf("previous-process", tid),
        )
        store.recoverInterruptedProposals()
        assertEquals(ChangeTransactionStore.Status.ROLLED_BACK, store.status(tid))
        assertEquals(ChangeTransactionStore.Status.ROLLED_BACK, store.status(unmarked))
        liveStore.close()
    }
}
