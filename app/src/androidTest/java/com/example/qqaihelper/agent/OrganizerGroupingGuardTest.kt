package com.example.qqaihelper.agent

import android.content.ContentValues
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.example.qqaihelper.data.EventRepository
import com.example.qqaihelper.data.ScheduleDbHelper
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class OrganizerGroupingGuardTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val name = "organizer-grouping-test.db"
    private lateinit var helper: ScheduleDbHelper
    private lateinit var store: ChangeTransactionStore
    private val db get() = helper.writableDatabase
    private val start = "2099-01-01T00:00:00.000Z"
    private val end = "2099-01-01T23:59:59.999Z"

    @Before fun setup() {
        context.deleteDatabase(name)
        helper = ScheduleDbHelper(context, name)
        store = ChangeTransactionStore(helper)
    }

    @After fun cleanup() {
        helper.close()
        context.deleteDatabase(name)
    }

    private fun event(timed: Boolean = false) = db.insertOrThrow("event", null, ContentValues().apply {
        put("title", "Course")
        put("created_at", start)
        if (timed) {
            put("start_at", start)
            put("end_at", end)
        }
    })

    private fun item(group: Long? = null, parent: Long? = null, schedule: Boolean = false) =
        db.insertOrThrow("item", null, ContentValues().apply {
            put("title", "Homework")
            put("created_at", start)
            put("type", if (schedule) "schedule" else "task")
            put("event_id", group)
            put("parent_id", parent)
            put("due", end)
            put("due_at", end)
        })

    private fun ref(id: Long) = EventRef(id.toString())
    private fun groupOf(id: Long): Long? =
        db.rawQuery("SELECT event_id FROM item WHERE id=?", arrayOf(id.toString())).use {
            check(it.moveToFirst())
            if (it.isNull(0)) null else it.getLong(0)
        }

    private fun mustReject(op: ChangeOperation) {
        assertThrows(IllegalArgumentException::class.java) { store.requireSafeGrouping(op) }
        val tid = store.begin()
        store.record(tid, op)
        val preview = store.preview(tid)
        assertEquals(setOf(1), store.conflictingIndices(preview))
        assertThrows(SelectionConflict::class.java) { store.confirmPreview(tid, preview.snapshot, setOf(1)) }
        store.rollback(tid)
    }

    @Test fun importedAndAllDayIntervalsCannotBeLostOrInheritedByChangingGroups() {
        val span = event(timed = true)
        val destination = event()
        val imported = item(span, schedule = true)
        val allDay = item(span, schedule = true)
        db.execSQL("UPDATE item SET source_app='iCalendar' WHERE id=?", arrayOf(imported))
        db.execSQL("UPDATE item SET due_raw='2099-01-01 全天' WHERE id=?", arrayOf(allDay))
        store.requireSafeGrouping(ChangeOperation.Attach(imported, ref(span)))
        mustReject(ChangeOperation.Attach(imported, null))
        mustReject(ChangeOperation.Attach(allDay, ref(destination)))
        mustReject(ChangeOperation.Attach(item(schedule = true), ref(span)))
        mustReject(ChangeOperation.MergeEvent(listOf(span, destination), "Merged", start))
        assertEquals(span, groupOf(imported))
        assertEquals(span, groupOf(allDay))
    }

    @Test fun manuallyArchivedDestinationCannotTakeAnOpenItem() {
        val archived = event()
        EventRepository(helper).archive(archived, System.currentTimeMillis())
        val incoming = item()
        mustReject(ChangeOperation.Attach(incoming, ref(archived)))
        mustReject(ChangeOperation.CreateItem("Other", ref(archived), end, start))
        assertNull(groupOf(incoming))
    }

    @Test fun newChildBlocksItsParentAtCommitButNotTheOtherSelectedRow() {
        for (python in listOf(false, true)) {
            val group = event()
            val parent = item()
            val independent = item()
            val tid = store.begin()
            store.record(tid, ChangeOperation.Attach(parent, ref(group)))
            store.record(tid, ChangeOperation.Attach(independent, ref(group)))
            val review = store.preview(tid)
            val approval = store.confirmPreview(tid, review.snapshot, setOf(1, 2))
            val child = item(parent = parent)
            assertEquals(setOf(1), assertThrows(SelectionConflict::class.java) {
                if (python) store.preparePythonCommit(tid, approval, start)
                else store.apply(tid, approval)
            }.indices)
            assertEquals(setOf(1), store.conflictingIndices(review))
            store.apply(tid, store.confirmPreview(tid, review.snapshot, setOf(2)))
            assertNull(groupOf(parent))
            assertNull(groupOf(child))
            assertEquals(group, groupOf(independent))
            mustReject(ChangeOperation.Attach(child, ref(group)))
        }
    }

    @Test fun splitCannotSeparateANewParentAndChildAcrossOriginalGroups() {
        val groups = listOf(event(), event())
        val parent = item(groups[0])
        val child = item(groups[1])
        val tid = store.begin()
        store.record(tid, ChangeOperation.MergeEvent(groups, "Merged", start))
        store.apply(tid, store.confirmPreview(tid, store.preview(tid).snapshot, setOf(1)))
        val merged = checkNotNull(groupOf(parent))
        db.execSQL("UPDATE item SET parent_id=? WHERE id=?", arrayOf(parent, child))
        mustReject(ChangeOperation.SplitEvent(merged))
        assertEquals(merged, groupOf(child))
        db.execSQL("UPDATE item SET parent_id=NULL WHERE id=?", arrayOf(child))
        store.requireSafeGrouping(ChangeOperation.SplitEvent(merged))
        EventRepository(helper).archive(groups[1], System.currentTimeMillis())
        mustReject(ChangeOperation.SplitEvent(merged))
        assertEquals(merged, groupOf(child))
    }

    @Test fun automaticallyArchivedGroupReopensAndUndoRespectsAnUnrelatedTaskReopenedSinceApply() {
        val archived = event()
        val existing = item(archived)
        db.execSQL("UPDATE item SET done=1 WHERE id=?", arrayOf(existing))
        db.execSQL("UPDATE event SET status='archived' WHERE id=?", arrayOf(archived))
        val incoming = item()
        val tid = store.begin()
        store.record(tid, ChangeOperation.Attach(incoming, ref(archived)))
        store.apply(tid, store.confirmPreview(tid, store.preview(tid).snapshot, setOf(1)))
        val token = checkNotNull(store.consumeUndoAuthorization())
        db.execSQL("UPDATE item SET done=0 WHERE id=?", arrayOf(existing))
        assertEquals(ChangeTransactionStore.Status.ROLLED_BACK, store.rollbackApplied(token).status)
        assertEquals("active", EventRepository(helper).get(archived)?.status)
        assertNull(groupOf(incoming))
    }
}
