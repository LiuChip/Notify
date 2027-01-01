package com.example.qqaihelper.agent

import android.content.ContentValues
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import androidx.core.database.sqlite.transaction
import com.example.qqaihelper.data.EventArchiveRefresher
import com.example.qqaihelper.data.ScheduleRevision
import com.example.qqaihelper.data.ScheduleTime
import com.example.qqaihelper.reminder.ReminderRecoveryStore
import com.example.qqaihelper.reminder.ReminderStore
import kotlinx.coroutines.CancellationException
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import java.util.Collections
import java.util.UUID
import java.util.WeakHashMap

/** Strongly typed in-app schedule changes. No SQL, file, or network payload is accepted. */
sealed interface ChangeOperation {
    data class CreateEvent(val title: String, val createdAt: String, val category: String? = null) : ChangeOperation
    data class CreateItem(val title: String, val eventRef: EventRef?, val due: String, val createdAt: String) : ChangeOperation
    data class Attach(val itemId: Long, val eventRef: EventRef?) : ChangeOperation
    data class SoftDelete(val itemId: Long, val deletedAt: String) : ChangeOperation
    data class RenameEvent(val eventId: Long, val title: String) : ChangeOperation
    data class MergeItem(val sourceIds: List<Long>, val title: String, val due: String, val createdAt: String) : ChangeOperation
    data class MergeEvent(val sourceIds: List<Long>, val title: String, val createdAt: String) : ChangeOperation
    data class SplitEvent(val eventId: Long) : ChangeOperation
}

private fun ChangeOperation.requiresStandaloneProposal(): Boolean =
    this is ChangeOperation.MergeEvent || this is ChangeOperation.SplitEvent

class EventRef internal constructor(val value: String)
data class Change(val index: Int, val description: String)
data class ApplyResult(val status: ChangeTransactionStore.Status, val affectedItemIds: Set<Long> = emptySet())

/** Persistent staging/apply bridge. Proposal execution never holds a DB transaction during model work. */
class ChangeTransactionStore(private val helper: SQLiteOpenHelper) : AutoCloseable {
    enum class Status { PROPOSED, APPLIED, ROLLED_BACK, STALE }
    class ApplyAuthorization internal constructor(
        internal val tid: String,
        internal val nonce: String,
        internal val revision: Int,
        internal val previewJson: String,
        internal val rowPreconditions: Map<String, String>,
        internal val targets: Map<Int, Set<String>>,
        internal val selectedIndices: List<Int>? = null,
    )
    data class UndoAuthorization(val transactionId: String, val token: String)
    private val capability = UUID.randomUUID().toString()
    private val lock = helper
    // Keep a displayed snapshot valid for a retry, without retaining closed Python-backed reviews.
    private val shownPreviews = Collections.newSetFromMap(WeakHashMap<ApplyAuthorization, Boolean>())
    private val authorizations = mutableMapOf<String, ApplyAuthorization>()
    private val lifecycleId = PROCESS_LIFECYCLE_ID

    private fun forgetPreview(tid: String) {
        shownPreviews.removeAll { it.tid == tid }
        authorizations.remove(tid)
    }

    /** Closes staging left by a process-dead lifecycle; live lifecycles are unaffected. */
    fun recoverInterruptedProposals() = synchronized(lock) {
        val db=helper.writableDatabase
        db.beginTransaction()
        try {
            db.execSQL("UPDATE change_transaction SET status='rolled_back', rolled_back_at=? WHERE kind='organizer' AND status='proposed' AND (lifecycle_id IS NULL OR lifecycle_id<>?)", arrayOf(utcNow(), lifecycleId))
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
    }

    fun begin(): String = begin(newBeginRequest())

    internal fun begin(request: BeginRequest): String = synchronized(lock) {
        require(request.lifecycleId == lifecycleId)
        helper.writableDatabase.execSQL(
            "INSERT INTO change_transaction(id,status,created_at,kind,lifecycle_id) VALUES(?, 'proposed', ?, 'organizer', ?)",
            arrayOf(request.transactionId, request.createdAt, request.lifecycleId)
        )
        request.transactionId
    }

    /** Returns app-owned identity/time inputs for the fixed Python begin script. */
    internal data class BeginRequest(val transactionId: String, val lifecycleId: String, val createdAt: String)

    internal fun newBeginRequest(now: String = ScheduleTime.iso(System.currentTimeMillis())): BeginRequest = synchronized(lock) {
        BeginRequest(UUID.randomUUID().toString(), lifecycleId, now)
    }

    private fun utcNow(): String = ScheduleTime.iso(System.currentTimeMillis())

    internal fun currentProposalRequest(transactionId: String): BeginRequest? = synchronized(lock) {
        helper.readableDatabase.rawQuery(
            "SELECT id, lifecycle_id, created_at FROM change_transaction WHERE id=? AND status='proposed' AND kind='organizer' AND lifecycle_id=?",
            arrayOf(transactionId, lifecycleId)
        ).use { cursor -> if (!cursor.moveToFirst()) null else BeginRequest(cursor.getString(0), cursor.getString(1), cursor.getString(2)) }
    }

    internal fun wasProposalRolledBack(request: BeginRequest): Boolean = synchronized(lock) {
        helper.readableDatabase.rawQuery(
            "SELECT 1 FROM change_transaction WHERE id=? AND lifecycle_id=? AND created_at=? AND kind='organizer' AND status='rolled_back'",
            arrayOf(request.transactionId, request.lifecycleId, request.createdAt)
        ).use { it.moveToFirst() }
    }

    internal fun isCurrentPythonProposal(transactionId: String): Boolean = synchronized(lock) {
        helper.readableDatabase.rawQuery(
            "SELECT 1 FROM change_transaction WHERE id=? AND status='proposed' AND kind='organizer' AND lifecycle_id=?",
            arrayOf(transactionId, lifecycleId)
        ).use { it.moveToFirst() }
    }

    /** Verifies the exact persisted row before admitting a Python-created proposal to the workflow. */
    internal fun adoptBegun(request: BeginRequest): String = synchronized(lock) {
        val row = helper.readableDatabase.rawQuery(
            "SELECT status, created_at, kind, lifecycle_id FROM change_transaction WHERE id=?",
            arrayOf(request.transactionId)
        ).use { cursor ->
            require(cursor.moveToFirst()) { "Python transaction was not persisted" }
            listOf(cursor.getString(0), cursor.getString(1), cursor.getString(2), cursor.getString(3))
        }
        require(row == listOf("proposed", request.createdAt, "organizer", request.lifecycleId) &&
            request.lifecycleId == lifecycleId) { "Python transaction does not match the app request" }
        request.transactionId
    }


    fun record(transactionId: String, operation: ChangeOperation): EventRef? = synchronized(lock) {
        val db = helper.writableDatabase
        db.beginTransaction()
        try {
            require(statusOf(db, transactionId) == Status.PROPOSED) { "Transaction is not proposed" }
            val existing = loadOps(db, transactionId)
            require(existing.none { it.requiresStandaloneProposal() } &&
                (!operation.requiresStandaloneProposal() || existing.isEmpty())) {
                "An event merge or split must be the only operation in a proposal"
            }
            if (operation is ChangeOperation.MergeEvent) {
                require(operation.sourceIds.size >= 2 && operation.sourceIds.distinct() == operation.sourceIds)
            }
            forgetPreview(transactionId)
            val seq = db.rawQuery("SELECT COALESCE(MAX(seq),0)+1 FROM change_operation WHERE transaction_id=?", arrayOf(transactionId)).use { it.moveToFirst(); it.getInt(0) }
            db.execSQL("INSERT INTO change_operation(transaction_id,seq,forward_sql,inverse_sql,forward_args,inverse_args) VALUES(?,?, '', '', ?, NULL)", arrayOf(transactionId, seq, encode(operation)))
            db.setTransactionSuccessful()
            if (operation is ChangeOperation.CreateEvent) EventRef("$transactionId:$seq") else null
        } finally { db.endTransaction() }
    }

    internal data class StageRequest(val transactionId: String, val lifecycleId: String, val sequence: Int, val payload: String)

    internal fun prepareStage(id: String, operation: ChangeOperation): StageRequest = synchronized(lock) {
        require(isCurrentPythonProposal(id)) { "Transaction is not a current organizer proposal" }
        val sequence = helper.readableDatabase.rawQuery(
            "SELECT COALESCE(MAX(seq),0)+1 FROM change_operation WHERE transaction_id=?", arrayOf(id)
        ).use { it.moveToFirst(); it.getInt(0) }
        StageRequest(id, lifecycleId, sequence, encode(operation))
    }

    internal fun adoptStage(request: StageRequest, operation: ChangeOperation): EventRef? = synchronized(lock) {
        require(isCurrentPythonProposal(request.transactionId) && request.lifecycleId == lifecycleId)
        val stored = helper.readableDatabase.rawQuery(
            "SELECT forward_args FROM change_operation WHERE transaction_id=? AND seq=?",
            arrayOf(request.transactionId, request.sequence.toString())
        ).use { if (it.moveToFirst()) it.getString(0) else null }
        require(stored == request.payload && request.payload == encode(operation)) { "Staged operation does not match app request" }
        forgetPreview(request.transactionId)
        if (operation is ChangeOperation.CreateEvent) EventRef("${request.transactionId}:${request.sequence}") else null
    }

    data class Preview(val changes: List<Change>, internal val snapshot: ApplyAuthorization)

    fun preview(tid: String): Preview = synchronized(lock) {
        helper.writableDatabase.transaction { capturePreview(this, tid) }.also(::rememberPreview)
    }

    /** Serialize the last revision check and the transition to review with all calendar writers. */
    fun previewIfCurrent(tid: String, expectedVersion: Long, publish: () -> Boolean): Preview? = synchronized(lock) {
        helper.writableDatabase.transaction {
            if (ScheduleRevision.read(this) != expectedVersion) return@transaction null
            val preview = capturePreview(this, tid)
            if (!publish()) throw CancellationException("Calendar review was cancelled")
            preview
        }?.also(::rememberPreview)
    }

    private fun rememberPreview(preview: Preview) {
        forgetPreview(preview.snapshot.tid)
        shownPreviews.add(preview.snapshot)
    }

    private fun capturePreview(db: SQLiteDatabase, tid: String): Preview {
        require(statusOf(db, tid) == Status.PROPOSED)
        val snapshot = captureAuthorization(db, tid)
        val ops = snapshot.operations()
        val stagedEvents = ops.mapIndexedNotNull { index, op ->
            (op as? ChangeOperation.CreateEvent)?.let { "$tid:${index + 1}" to it.title }
        }.toMap()
        return Preview(ops.mapIndexed { i, op -> Change(i + 1, describe(op, snapshot.rowPreconditions, stagedEvents)) }, snapshot)
    }

    private fun ApplyAuthorization.operations(): List<ChangeOperation> {
        val staged = JSONArray(previewJson)
        return (0 until staged.length()).map { decode(staged.getJSONObject(it).toString()) }
    }

    private fun ApplyAuthorization.choices() = OrganizerSelection(tid, operations(), rowPreconditions)

    internal fun previewOperations(preview: Preview): List<ChangeOperation> = preview.snapshot.operations()

    private fun groupingGuard(db: SQLiteDatabase) = OrganizerGroupingGuard(db) { eventId ->
        splitMembership(checkNotNull(rowJson(db, "event", eventId))).second
    }

    internal fun requireSafeGrouping(operation: ChangeOperation) = synchronized(lock) {
        require(groupingGuard(helper.readableDatabase).allows(operation)) {
            "Organizer cannot change protected calendar intervals, archived groups or task relationships"
        }
    }

    fun selectableIndices(preview: Preview): Set<Int> = preview.snapshot.choices().selectable

    fun conflictingIndices(preview: Preview): Set<Int> = synchronized(lock) {
        val visible = selectableIndices(preview)
        helper.writableDatabase.transaction {
            changedIndices(this, preview.snapshot).intersect(visible)
        }
    }

    private fun requireDisplayed(tid: String, snapshot: ApplyAuthorization) {
        require(tid == snapshot.tid && snapshot.nonce == capability) { "Confirmation does not match displayed preview" }
        check(snapshot in shownPreviews) { "Preview must be displayed before confirmation" }
    }

    fun confirmPreview(tid: String, shownSnapshot: ApplyAuthorization): ApplyAuthorization = synchronized(lock) {
        val db = helper.readableDatabase
        require(statusOf(db, tid) == Status.PROPOSED)
        requireDisplayed(tid, shownSnapshot)
        shownPreviews.remove(shownSnapshot)
        val authorization = captureAuthorization(db, tid)
        require(shownSnapshot.revision == authorization.revision && shownSnapshot.previewJson == authorization.previewJson && shownSnapshot.rowPreconditions == authorization.rowPreconditions) { "Proposal changed after preview" }
        require(authorization.operations().all(groupingGuard(db)::allows)) { "Unsafe organizer grouping" }
        authorizations[tid] = authorization
        authorization
    }

    fun confirmPreview(tid: String, shownSnapshot: ApplyAuthorization, selected: Set<Int>): ApplyAuthorization =
        synchronized(lock) {
            requireDisplayed(tid, shownSnapshot)
            authorizations.remove(tid)
            val indices = shownSnapshot.choices().expanded(selected)
            val targets = shownSnapshot.targets.filterKeys(indices.toSet()::contains)
            val keys = targets.values.flatten().toSet()
            val authorization = ApplyAuthorization(
                tid, capability, shownSnapshot.revision, shownSnapshot.previewJson,
                shownSnapshot.rowPreconditions.filterKeys(keys::contains), targets, indices,
            )
            helper.writableDatabase.transaction {
                require(statusOf(this, tid) == Status.PROPOSED)
                checkedOperations(this, authorization)
                checkSelection(this, authorization)
            }
            authorizations[tid] = authorization
            authorization
        }

    private fun checkSelection(db: SQLiteDatabase, authorization: ApplyAuthorization) {
        val conflicts = changedIndices(db, authorization)
        if (conflicts.isNotEmpty()) throw SelectionConflict(conflicts)
    }

    private fun changedIndices(
        db: SQLiteDatabase, snapshot: ApplyAuthorization, ignoreTimestamp: Boolean = true,
    ): Set<Int> {
        val changed = snapshot.rowPreconditions.filter { (key, expected) ->
            val (table, rawId) = key.split(":", limit = 2)
            val id = rawId.toLong()
            when (table) {
                "children" -> JSONArray(itemIdsForEvent(db, id).sorted()).toString() != expected
                "reminders" -> reminderSnapshot(db, id) != expected
                else -> {
                    val current = rowJson(db, table, id)
                    if (current == null || expected == "<missing>") return@filter true
                    if (!ignoreTimestamp) return@filter current.toString() != expected
                    // An unrelated timestamp touch does not change the proposal. Undo captures the live row.
                    current.remove("updated_at")
                    val baseline = JSONObject(expected).apply { remove("updated_at") }
                    !rowEquals(current, baseline)
                }
            }
        }.keys
        // A parent can acquire a child without changing its own row. Recheck the live
        // grouping constraints inside the same transaction as each selected write.
        val guard = groupingGuard(db)
        val operations = snapshot.operations()
        return snapshot.targets.filter { (index, keys) ->
            keys.any(changed::contains) || !guard.allows(operations[index - 1])
        }.keys
    }

    /** Deletion and item merging pause explicit reminders. Delivery metadata is not a user edit. */
    private fun reminderSnapshot(db: SQLiteDatabase, item: Long): String {
        val rows = ReminderStore.list(db, item).filter { it.explicit && it.status != "canceled" }.sortedBy { it.id }
        return JSONArray(rows.map {
            JSONArray().put(it.id).put(it.triggerAt).put(it.label ?: JSONObject.NULL)
                .put(it.recurrenceRule ?: JSONObject.NULL).put(it.localTime ?: JSONObject.NULL)
        }).toString()
    }

    private fun captureAuthorization(db: SQLiteDatabase, tid: String): ApplyAuthorization {
        val snapshot = JSONArray()
        rawOperations(db, tid, snapshot)
        val preconditions = linkedMapOf<String, String>()
        val targets = linkedMapOf<Int, Set<String>>()
        for (index in 0 until snapshot.length()) {
            val op = decode(snapshot.getJSONObject(index).toString())
            val keys = linkedSetOf<String>()
            fun save(table: String, id: Long) {
                val key = "$table:$id"
                keys += key
                preconditions.getOrPut(key) { rowJson(db, table, id)?.toString() ?: "<missing>" }
            }
            fun saveItem(id: Long, affectsReminders: Boolean = false) {
                save("item", id)
                if (affectsReminders) {
                    keys += "reminders:$id"
                    preconditions.getOrPut("reminders:$id") { reminderSnapshot(db, id) }
                }
                preconditions.getValue("item:$id").takeUnless { it == "<missing>" }?.let {
                    nullableLong(JSONObject(it), "event_id")?.let { event -> save("event", event) }
                }
            }
            fun saveChildren(id: Long) {
                val children = itemIdsForEvent(db, id).sorted()
                keys += "children:$id"
                preconditions["children:$id"] = JSONArray(children).toString()
                children.forEach { save("item", it) }
            }
            when(op) {
                is ChangeOperation.Attach -> {
                    saveItem(op.itemId)
                    op.eventRef?.value?.toLongOrNull()?.let { save("event", it) }
                }
                is ChangeOperation.SoftDelete -> saveItem(op.itemId, affectsReminders = true)
                is ChangeOperation.RenameEvent -> save("event",op.eventId)
                is ChangeOperation.MergeItem -> op.sourceIds.forEach { saveItem(it, affectsReminders = true) }
                is ChangeOperation.MergeEvent -> op.sourceIds.forEach { id ->
                    save("event", id)
                    saveChildren(id)
                }
                is ChangeOperation.SplitEvent -> {
                    save("event", op.eventId)
                    val (sources, destinations) = splitMembership(checkNotNull(rowJson(db, "event", op.eventId)))
                    (sources + op.eventId).forEach { id ->
                        save("event", id)
                        saveChildren(id)
                    }
                    require(itemIdsForEvent(db, op.eventId) == destinations.keys) { "Merged event membership has changed" }
                    require(sources.all { rowJson(db, "event", it) != null && itemIdsForEvent(db, it).isEmpty() }) {
                        "Original events are missing or have acquired new items"
                    }
                }
                is ChangeOperation.CreateItem -> op.eventRef?.value?.toLongOrNull()?.let{save("event",it)}
                else -> Unit
            }
            targets[index + 1] = keys
        }
        return ApplyAuthorization(tid, capability, snapshot.length(), snapshot.toString(), preconditions, targets)
    }

    private fun rawOperations(db: SQLiteDatabase, tid: String, normalized: JSONArray): JSONArray {
        val operations = JSONArray()
        db.rawQuery(
            "SELECT seq,forward_args FROM change_operation WHERE transaction_id=? ORDER BY seq", arrayOf(tid)
        ).use { cursor ->
            while (cursor.moveToNext()) {
                require(cursor.getInt(0) == operations.length() + 1) { "Proposal operations are out of sequence" }
                val raw = cursor.getString(1)
                operations.put(raw)
                normalized.put(JSONObject(raw))
            }
        }
        return operations
    }

    private fun checkedOperations(db: SQLiteDatabase, authorization: ApplyAuthorization): JSONArray {
        val normalized = JSONArray()
        val operations = rawOperations(db, authorization.tid, normalized)
        require(operations.length() == authorization.revision && normalized.toString() == authorization.previewJson) {
            "Preview changed after confirmation"
        }
        return operations
    }

    internal data class PythonCommitRequest(val payload: JSONObject, val undo: UndoAuthorization)

    /** Converts a one-time app confirmation into the fixed Python writer's request. */
    internal fun preparePythonCommit(tid: String, authorization: ApplyAuthorization, now: String): PythonCommitRequest = synchronized(lock) {
        require(authorization.tid == tid && authorization.nonce == capability &&
            authorizations[tid] === authorization) { "Apply requires the latest preview confirmation" }
        authorizations.remove(tid)
        val operations = helper.writableDatabase.transaction {
            require(isCurrentPythonProposal(tid)) { "Transaction is not a current organizer proposal" }
            if (authorization.selectedIndices != null) checkSelection(this, authorization)
            else check(authorization.operations().all(groupingGuard(this)::allows)) { "Unsafe organizer grouping" }
            checkedOperations(this, authorization)
        }
        val rows = JSONObject()
        authorization.rowPreconditions.forEach { (key, value) ->
            rows.put(key, when {
                value == "<missing>" -> JSONObject.NULL
                key.startsWith("children:") || key.startsWith("reminders:") -> JSONArray(value)
                else -> JSONObject(value)
            })
        }
        val token = UUID.randomUUID().toString()
        val payload = JSONObject()
            .put("transaction_id", tid)
            .put("lifecycle_id", lifecycleId)
            .put("operations", operations)
            .put("rows", rows)
            .put("now", now)
            .put("undo_hash", sha256(token))
        authorization.selectedIndices?.let { payload.put("selected_indices", JSONArray(it)) }
        PythonCommitRequest(payload, UndoAuthorization(tid, token))
    }

    /** Keep only the selected operations and their dependencies in the same transaction as apply. */
    private fun compactSelection(db: SQLiteDatabase, authorization: ApplyAuthorization) {
        val indices = authorization.selectedIndices ?: return
        if (indices.size == authorization.revision) return
        val tid = authorization.tid
        val compacted = OrganizerSelection.compact(tid, authorization.operations(), indices)
        check(db.delete("change_operation", "transaction_id=?", arrayOf(tid)) == authorization.revision)
        compacted.forEachIndexed { i, op ->
            db.execSQL(
                "INSERT INTO change_operation(transaction_id,seq,forward_sql,inverse_sql,forward_args,inverse_args) VALUES(?,?, '', '', ?, NULL)",
                arrayOf(tid, i + 1, encode(op)),
            )
        }
    }

    fun apply(tid: String, authorization: ApplyAuthorization, beforeCommit: (UndoAuthorization) -> Unit = {}): ApplyResult = synchronized(lock) {
        require(authorization.tid == tid && authorization.nonce == capability) { "Apply requires trusted confirmation" }
        require(authorizations[tid] === authorization) { "Apply requires the latest preview confirmation" }
        val db = helper.writableDatabase
        db.beginTransaction()
        try {
            require(statusOf(db, tid) == Status.PROPOSED) { "Transaction is not proposed" }
            checkedOperations(db, authorization)
            if (authorization.selectedIndices != null) {
                authorizations.remove(tid)
                checkSelection(db, authorization)
                compactSelection(db, authorization)
            } else {
                check(changedIndices(db, authorization, ignoreTimestamp = false).isEmpty()) { "Target changed after preview" }
            }
            val stagedEvents = mutableMapOf<String, Long>()
            val affectedItems = linkedSetOf<Long>()
            val touchedEvents = linkedSetOf<Long>()
            val ops = loadOps(db, tid)
            val initialItemRows = ops.flatMap { op -> when(op) { is ChangeOperation.Attach -> listOf(op.itemId); is ChangeOperation.SoftDelete -> listOf(op.itemId); is ChangeOperation.MergeItem -> op.sourceIds; else -> emptyList() } }.distinct().associateWith { rowJson(db,"item",it) }
            val stagedEventRefs = ops.withIndex().filter { it.value is ChangeOperation.CreateEvent }.associate { "$tid:${it.index + 1}" to (it.index + 1) }
            val touchedEventBefore = mutableMapOf<Long, JSONObject>()
            val touchedEventChildrenBefore = mutableMapOf<Long, Set<Long>>()
            ops.forEach { op ->
                val ids = when (op) {
                    is ChangeOperation.RenameEvent -> setOf(op.eventId)
                    is ChangeOperation.MergeEvent -> op.sourceIds.toSet()
                    is ChangeOperation.SplitEvent -> splitMembership(checkNotNull(rowJson(db, "event", op.eventId))).first + op.eventId
                    is ChangeOperation.CreateItem -> setOfNotNull(op.eventRef?.value?.takeUnless(stagedEventRefs::containsKey)?.toLongOrNull())
                    is ChangeOperation.Attach -> setOfNotNull(op.eventRef?.value?.takeUnless(stagedEventRefs::containsKey)?.toLongOrNull(), rowJson(db,"item",op.itemId)?.let { nullableLong(it,"event_id") })
                    is ChangeOperation.SoftDelete -> setOfNotNull(rowJson(db,"item",op.itemId)?.let { nullableLong(it,"event_id") })
                    is ChangeOperation.MergeItem -> op.sourceIds.mapNotNull { rowJson(db,"item",it)?.let { row -> nullableLong(row,"event_id") } }.toSet()
                    else -> emptySet()
                }
                ids.forEach { id -> rowJson(db,"event",id)?.let {
                    if (touchedEventBefore.putIfAbsent(id,it) == null) touchedEventChildrenBefore[id] = itemIdsForEvent(db,id)
                } }
            }
            ops.forEachIndexed { i, op ->
                val inverse = execute(db, op, tid, i + 1, stagedEvents, affectedItems, touchedEvents)
                db.execSQL("UPDATE change_operation SET inverse_args=? WHERE transaction_id=? AND seq=?", arrayOf(inverse.toString(), tid, i + 1))
            }
            val eventChanges = JSONObject()
            touchedEvents.forEach { eventId ->
                val before = touchedEventBefore[eventId] ?: rowJson(db,"event",eventId) ?: return@forEach
                EventArchiveRefresher.refresh(db,eventId,System.currentTimeMillis())
                val after = rowJson(db,"event",eventId) ?: return@forEach
                eventChanges.put(eventId.toString(),JSONObject().put("before",before).put("after",after).put("beforeChildren",JSONArray(touchedEventChildrenBefore[eventId].orEmpty().toList())).put("afterChildren",JSONArray(itemIdsForEvent(db,eventId).toList())))
                affectedItems += reminderItemIdsForEvent(db,eventId)
            }
            for ((seq, inv, op) in db.rawQuery("SELECT seq,inverse_args,forward_args FROM change_operation WHERE transaction_id=? ORDER BY seq", arrayOf(tid)).use { c -> buildList { while(c.moveToNext()) add(Triple(c.getInt(0),JSONObject(c.getString(1)),decode(c.getString(2)))) } }) {
                when(op) {
                    is ChangeOperation.Attach, is ChangeOperation.SoftDelete -> { val itemId=if(op is ChangeOperation.Attach) op.itemId else (op as ChangeOperation.SoftDelete).itemId; inv.put("beforeItem",initialItemRows[itemId]); inv.put("afterItem",rowJson(db,"item",itemId)) }
                    is ChangeOperation.RenameEvent -> { inv.put("beforeEvent",rowJson(db,"event",op.eventId)?.let { initialEvent -> touchedEventBefore[op.eventId] ?: initialEvent }); inv.put("afterEvent",rowJson(db,"event",op.eventId)) }
                    is ChangeOperation.MergeItem -> { val arr=JSONArray(); op.sourceIds.distinct().forEach { arr.put(initialItemRows[it]) }; inv.put("beforeItems",arr); inv.put("afterItems",JSONArray().also { a -> op.sourceIds.distinct().forEach { a.put(rowJson(db,"item",it)) } }) }
                    else -> Unit
                }
                db.execSQL("UPDATE change_operation SET inverse_args=? WHERE transaction_id=? AND seq=?",arrayOf(inv.toString(),tid,seq))
            }
            if (eventChanges.length() > 0) db.rawQuery("SELECT seq,inverse_args FROM change_operation WHERE transaction_id=? ORDER BY seq LIMIT 1",arrayOf(tid)).use { c ->
                if(c.moveToFirst()) db.execSQL("UPDATE change_operation SET inverse_args=? WHERE transaction_id=? AND seq=?",arrayOf(JSONObject(c.getString(1)).put("eventUndo",eventChanges).toString(),tid,c.getInt(0)))
            }
            for (eventId in touchedEvents) {
                val snapshot = rowJson(db,"event",eventId) ?: continue
                db.rawQuery("SELECT seq,inverse_args FROM change_operation WHERE transaction_id=?",arrayOf(tid)).use { c -> while(c.moveToNext()) {
                    val args=JSONObject(c.getString(1)); val refersToEvent=args.optLong("createdEventId",-1L)==eventId || args.optJSONObject("beforeEvent")?.optLong("id",-1L)==eventId
                    if(refersToEvent) db.execSQL("UPDATE change_operation SET inverse_args=? WHERE transaction_id=? AND seq=?",arrayOf(args.put("afterEvent",snapshot).put("afterChildren",JSONArray(itemIdsForEvent(db,eventId).toList())).toString(),tid,c.getInt(0)))
                } }
            }
            refreshTouchedReminders(db,affectedItems)
            check(db.update("change_transaction",ContentValues().apply { put("status","applied"); put("applied_at",utcNow()) },"id=? AND status='proposed'",arrayOf(tid))==1) { "Transaction changed during apply" }
            val rawToken=UUID.randomUUID().toString()
            val tokenHash=sha256(rawToken)
            check(db.update("change_transaction",ContentValues().apply { put("undo_token_hash",tokenHash) },"id=? AND status='applied'",arrayOf(tid))==1)
            val undoAuthorization = UndoAuthorization(tid,rawToken)
            beforeCommit(undoAuthorization)
            db.setTransactionSuccessful()
            forgetPreview(tid)
            ApplyResult(Status.APPLIED,affectedItems).also { pendingUndoAuthorization=undoAuthorization }
        } finally { db.endTransaction() }
    }

    private var pendingUndoAuthorization: UndoAuthorization? = null
    fun consumeUndoAuthorization(): UndoAuthorization? = synchronized(lock) { pendingUndoAuthorization.also { pendingUndoAuthorization = null } }
    fun resumeUndoAuthorization(tid:String,token:String): UndoAuthorization? = synchronized(lock) {
        val stored=helper.readableDatabase.rawQuery("SELECT undo_token_hash FROM change_transaction WHERE id=? AND kind='organizer' AND status='applied'",arrayOf(tid)).use{if(it.moveToFirst()) it.getString(0) else null}
        if(stored!=null && stored==sha256(token)) UndoAuthorization(tid,token) else null
    }

    fun rollback(tid: String): Status = rollback(tid, utcNow())

    internal fun rollback(tid: String, rolledBackAt: String): Status = synchronized(lock) {
        val db=helper.writableDatabase; db.beginTransaction()
        try {
            if(statusOf(db,tid)!=Status.PROPOSED) return@synchronized Status.STALE
            check(db.update("change_transaction",ContentValues().apply { put("status","rolled_back"); put("rolled_back_at",rolledBackAt) },"id=? AND status='proposed'",arrayOf(tid))==1)
            db.setTransactionSuccessful(); forgetPreview(tid); Status.ROLLED_BACK
        } finally { db.endTransaction() }
    }

    fun rollbackApplied(authorization: UndoAuthorization): ApplyResult = synchronized(lock) {
        val tid=authorization.transactionId; val db=helper.writableDatabase; db.beginTransaction()
        try {
            val hash=db.rawQuery("SELECT undo_token_hash FROM change_transaction WHERE id=? AND kind='organizer' AND status='applied'",arrayOf(tid)).use{if(it.moveToFirst())it.getString(0) else null}
            if(hash==null || hash!=sha256(authorization.token)) return@synchronized ApplyResult(Status.STALE)
            val rows=db.rawQuery("SELECT seq,inverse_args,forward_args FROM change_operation WHERE transaction_id=? ORDER BY seq DESC",arrayOf(tid)).use{c->buildList{while(c.moveToNext()) add(Triple(c.getInt(0),JSONObject(c.getString(1)),decode(c.getString(2))))}}
            val affected=linkedSetOf<Long>(); val createdEventIds=rows.filter{it.second.has("createdEventId")}.map{it.second.getLong("createdEventId")}.toSet()
            val eventUndo=rows.firstNotNullOfOrNull{it.second.optJSONObject("eventUndo")}?:JSONObject()
            val eventKeys=eventUndo.keys(); while(eventKeys.hasNext()){
                val id=eventKeys.next().toLong()
                if(id !in createdEventIds){
                    val snap=eventUndo.getJSONObject(id.toString())
                    if(!rowEquals(rowJson(db,"event",id),snap.optJSONObject("after")))return@synchronized ApplyResult(Status.STALE)
                    val snapshot = eventUndo.getJSONObject(id.toString())
                    val expectedChildren=snapshot.getJSONArray("afterChildren").let{a->(0 until a.length()).map(a::getLong).toSet()}
                    if(itemIdsForEvent(db,id)!=expectedChildren)return@synchronized ApplyResult(Status.STALE)
                }
            }
            for((_,inv,op) in rows) if(op is ChangeOperation.CreateEvent || op is ChangeOperation.MergeEvent){
                val id=inv.getLong("createdEventId")
                val expected=inv.optJSONArray("afterChildren")?.let{a->(0 until a.length()).map(a::getLong).toSet()}?:emptySet()
                if(itemIdsForEvent(db,id)!=expected)return@synchronized ApplyResult(Status.STALE)
            }
            val finalItems=mutableMapOf<Long,JSONObject>(); val beforeItems=mutableMapOf<Long,JSONObject>(); val finalEvents=mutableMapOf<Long,JSONObject>(); val beforeEvents=mutableMapOf<Long,JSONObject>()
            rows.forEach{(_,inv,op)-> when(op){
                is ChangeOperation.CreateItem -> inv.optJSONObject("afterItem")?.let{finalItems[inv.getLong("createdItemId")]=it}
                is ChangeOperation.Attach,is ChangeOperation.SoftDelete->{val id=inv.getJSONObject("beforeItem").getLong("id");inv.optJSONObject("afterItem")?.let{finalItems[id]=it};beforeItems[id]=inv.getJSONObject("beforeItem")}
                is ChangeOperation.MergeItem->{val id=inv.getLong("createdItemId");inv.optJSONObject("afterItem")?.let{finalItems[id]=it};val b=inv.getJSONArray("beforeItems");val a=inv.getJSONArray("afterItems");for(i in 0 until b.length()){val source=b.getJSONObject(i).getLong("id");beforeItems[source]=b.getJSONObject(i);finalItems[source]=a.getJSONObject(i)}}
                is ChangeOperation.RenameEvent->{val b=inv.getJSONObject("beforeEvent");beforeEvents[b.getLong("id")]=b;inv.optJSONObject("afterEvent")?.let{finalEvents[b.getLong("id")]=it}}
                is ChangeOperation.CreateEvent->inv.optJSONObject("afterEvent")?.let{finalEvents[inv.getLong("createdEventId")]=it}
                is ChangeOperation.SplitEvent -> {
                    val items = inv.getJSONArray("afterItems")
                    for (i in 0 until items.length()) {
                        val row = items.getJSONObject(i)
                        finalItems[row.getLong("id")] = row
                    }
                }
                is ChangeOperation.MergeEvent -> {
                    finalEvents[inv.getLong("createdEventId")] = inv.getJSONObject("afterEvent")
                    val items = inv.getJSONArray("afterItems")
                    for (i in 0 until items.length()) {
                        val row = items.getJSONObject(i)
                        finalItems[row.getLong("id")] = row
                    }
                }
            }}
            for((id,row) in finalItems) if(!rowEquals(rowJson(db,"item",id),row)) return@synchronized ApplyResult(Status.STALE)
            for((id,row) in finalEvents) if(!rowEquals(rowJson(db,"event",id),row)) return@synchronized ApplyResult(Status.STALE)
            for((_,inv,op) in rows) when(op){
                is ChangeOperation.CreateEvent->{val id=inv.getLong("createdEventId"); if(rowJson(db,"event",id)==null)return@synchronized ApplyResult(Status.STALE); db.delete("event","id=?",arrayOf(id.toString()))}
                is ChangeOperation.CreateItem->{val id=inv.getLong("createdItemId");db.delete("item","id=?",arrayOf(id.toString()));affected+=id}
                is ChangeOperation.Attach,is ChangeOperation.SoftDelete->{val b=inv.getJSONObject("beforeItem");replaceRow(db,"item",b);affected+=b.getLong("id")}
                is ChangeOperation.RenameEvent->{val b=inv.getJSONObject("beforeEvent");replaceRow(db,"event",b)}
                is ChangeOperation.MergeItem -> {
                    val sources = inv.getJSONArray("beforeItems")
                    for (i in 0 until sources.length()) {
                        val row = sources.getJSONObject(i)
                        replaceRow(db, "item", row)
                        affected += row.getLong("id")
                    }
                    val id = inv.getLong("createdItemId")
                    db.delete("item", "id=?", arrayOf(id.toString()))
                    affected += id
                }
                is ChangeOperation.MergeEvent, is ChangeOperation.SplitEvent -> {
                    val items = inv.getJSONArray("beforeItems")
                    for (i in 0 until items.length()) {
                        val row = items.getJSONObject(i)
                        replaceRow(db, "item", row)
                        affected += row.getLong("id")
                    }
                    if (op is ChangeOperation.MergeEvent) {
                        check(db.delete("event", "id=?", arrayOf(inv.getLong("createdEventId").toString())) == 1)
                    }
                }
            }
            val eventIds = eventUndo.keys()
            while (eventIds.hasNext()) {
                val id = eventIds.next().toLong()
                if (id !in createdEventIds) {
                    replaceRow(db, "event", eventUndo.getJSONObject(id.toString()).getJSONObject("before"))
                    // An unrelated child may have been reopened since the move.
                    EventArchiveRefresher.refresh(db, id, System.currentTimeMillis())
                    affected += reminderItemIdsForEvent(db, id)
                }
            }
            refreshTouchedReminders(db,affected)
            check(db.update("change_transaction",ContentValues().apply{put("status","rolled_back");put("rolled_back_at",utcNow());putNull("undo_token_hash")},"id=? AND status='applied' AND undo_token_hash=?",arrayOf(tid,hash))==1)
            db.setTransactionSuccessful();ApplyResult(Status.ROLLED_BACK,affected)
        } finally { db.endTransaction() }
    }

    fun status(tid: String): Status = synchronized(lock) { statusOf(helper.readableDatabase, tid) }

    private fun execute(db: SQLiteDatabase, op: ChangeOperation, tid: String, seq: Int, staged: MutableMap<String, Long>, affected: MutableSet<Long>, touchedEvents: MutableSet<Long>): JSONObject {
        fun item(id: Long) = rowJson(db, "item", id)
        fun event(id: Long) = rowJson(db, "event", id)
        val inverse = JSONObject()
        when (op) {
            is ChangeOperation.CreateEvent -> {
                val id = db.insertOrThrow("event", null, ContentValues().apply { put("title", op.title); put("category", op.category); put("status", "active"); put("created_at", op.createdAt) })
                staged["$tid:$seq"] = id; touchedEvents += id; inverse.put("createdEventId", id).put("afterEvent", rowJson(db, "event", id))
            }
            is ChangeOperation.CreateItem -> {
                val eventId = resolveEvent(op.eventRef, staged)
                val id = db.insertOrThrow("item", null, ContentValues().apply {
                    put("title", op.title)
                    put("event_id", eventId)
                    put("type", "task")
                    put("due", op.due)
                    put("due_at", op.due)
                    put("created_at", op.createdAt)
                    put("ai_created", 1)
                })
                affected += id; eventId?.let(touchedEvents::add); inverse.put("createdItemId", id).put("afterItem", rowJson(db, "item", id))
            }
            is ChangeOperation.Attach -> {
                val before = item(op.itemId) ?: error("Missing item")
                val eventId = resolveEvent(op.eventRef, staged)
                val values = ContentValues().apply { if (eventId == null) putNull("event_id") else put("event_id", eventId) }
                check(db.update("item", values, "id=? AND deleted_at IS NULL AND merged_into IS NULL AND (event_id=? OR (event_id IS NULL AND ? IS NULL))", arrayOf(op.itemId.toString(), nullableLong(before, "event_id")?.toString(), nullableLong(before, "event_id")?.toString())) == 1) { "Missing or concurrently changed item" }
                affected += op.itemId; nullableLong(before, "event_id")?.let(touchedEvents::add); eventId?.let(touchedEvents::add)
                inverse.put("beforeItem", before).put("afterItem", rowJson(db, "item", op.itemId)).put("afterEventId", eventId ?: JSONObject.NULL)
            }
            is ChangeOperation.SoftDelete -> {
                val before = item(op.itemId) ?: error("Missing item")
                check(db.update("item", ContentValues().apply { put("deleted_at", op.deletedAt) }, "id=? AND (deleted_at=? OR (deleted_at IS NULL AND ? IS NULL))", arrayOf(op.itemId.toString(), nullableString(before, "deleted_at"), nullableString(before, "deleted_at"))) == 1) { "Missing or concurrently changed item" }
                affected += op.itemId; nullableLong(before, "event_id")?.let(touchedEvents::add)
                inverse.put("beforeItem", before).put("afterItem", rowJson(db, "item", op.itemId))
            }
            is ChangeOperation.RenameEvent -> {
                val before = event(op.eventId) ?: error("Missing event")
                check(db.update("event", ContentValues().apply { put("title", op.title) }, "id=? AND title=?", arrayOf(op.eventId.toString(), before.getString("title"))) == 1) { "Concurrent event edit" }
                touchedEvents += op.eventId; inverse.put("beforeEvent", before).put("afterEvent", rowJson(db, "event", op.eventId))
            }
            is ChangeOperation.MergeItem -> {
                require(op.sourceIds.isNotEmpty()); val ids = op.sourceIds.distinct(); val snapshots = JSONArray()
                ids.forEach { id -> snapshots.put(item(id) ?: error("Missing merge source")) }
                val mergedId = db.insertOrThrow("item", null, ContentValues().apply { put("title", op.title); put("type", "memo"); put("due", op.due); put("created_at", op.createdAt); put("source_items", JSONObject().put("source_ids", JSONArray(ids)).toString()) })
                ids.forEachIndexed { index, id -> check(db.update("item", ContentValues().apply { put("merged_into", mergedId) }, "id=? AND merged_into IS NULL AND deleted_at IS NULL", arrayOf(id.toString())) == 1) { "Missing or concurrently changed source item" }; affected += id; nullableLong(snapshots.getJSONObject(index), "event_id")?.let(touchedEvents::add) }
                affected += mergedId; inverse.put("createdItemId", mergedId).put("afterItem", rowJson(db, "item", mergedId)).put("beforeItems", snapshots).put("afterItems", JSONArray().also { a -> ids.forEach { a.put(rowJson(db, "item", it)) } })
            }
            is ChangeOperation.MergeEvent -> {
                val sources = op.sourceIds.map { id -> checkNotNull(event(id)) { "Missing source event" } }
                val beforeItems = mutableListOf<JSONObject>()
                val provenance = JSONArray(sources.map { source ->
                    val id = source.getLong("id")
                    val children = itemIdsForEvent(db, id).map { checkNotNull(item(it)) }
                        .sortedWith(compareBy({ it.getString("due") }, { it.getLong("id") }))
                    beforeItems += children
                    JSONObject().put("id", id).put("title", source.getString("title"))
                        .put("items", JSONArray(children))
                })
                val merged = db.insertOrThrow("event", null, ContentValues().apply {
                    put("title", op.title)
                    put("created_at", op.createdAt)
                    put("merged_from", provenance.toString())
                })
                for (id in op.sourceIds) {
                    db.update("item", ContentValues().apply { put("event_id", merged) }, "event_id=?", arrayOf(id.toString()))
                    check(db.update("event", ContentValues().apply { put("status", "archived") }, "id=?", arrayOf(id.toString())) == 1)
                    touchedEvents += id
                }
                touchedEvents += merged
                val itemIds = beforeItems.map { it.getLong("id") }
                affected += itemIds
                inverse.put("createdEventId", merged).put("beforeItems", JSONArray(beforeItems))
                    .put("afterItems", JSONArray(itemIds.map { checkNotNull(item(it)) }))
            }
            is ChangeOperation.SplitEvent -> {
                val (sources, destinations) = splitMembership(checkNotNull(event(op.eventId)))
                val beforeItems = destinations.keys.map { checkNotNull(item(it)) }
                destinations.forEach { (itemId, sourceId) ->
                    check(db.update("item", ContentValues().apply { put("event_id", sourceId) },
                        "id=? AND event_id=?", arrayOf(itemId.toString(), op.eventId.toString())) == 1)
                }
                check(db.update("event", ContentValues().apply { put("status", "archived") },
                    "id=?", arrayOf(op.eventId.toString())) == 1)
                touchedEvents += sources
                touchedEvents += op.eventId
                affected += destinations.keys
                inverse.put("beforeItems", JSONArray(beforeItems))
                    .put("afterItems", JSONArray(destinations.keys.map { checkNotNull(item(it)) }))
            }
        }
        return inverse
    }

    private fun splitMembership(event: JSONObject): Pair<Set<Long>, Map<Long, Long>> {
        val provenance = JSONArray(requireNotNull(nullableString(event, "merged_from")) { "Event has no merge history" })
        val eventId = event.getLong("id")
        val sources = linkedSetOf<Long>()
        val destinations = linkedMapOf<Long, Long>()
        for (i in 0 until provenance.length()) {
            val source = provenance.getJSONObject(i)
            val id = source.getLong("id")
            require(id > 0 && id != eventId && sources.add(id)) { "Invalid merge history" }
            val items = source.getJSONArray("items")
            for (j in 0 until items.length()) {
                val item = items.getJSONObject(j)
                val itemId = item.getLong("id")
                require(itemId > 0 && item.getLong("event_id") == id && destinations.put(itemId, id) == null) {
                    "Invalid item membership in merge history"
                }
            }
        }
        require(sources.size >= 2) { "Invalid merge history" }
        return sources to destinations
    }

    private fun encode(op: ChangeOperation): String = when (op) {
        is ChangeOperation.CreateEvent -> JSONObject().put("kind", "CreateEvent").put("title", op.title).put("createdAt", op.createdAt).put("category", op.category).toString()
        is ChangeOperation.CreateItem -> JSONObject().put("kind", "CreateItem").put("title", op.title).put("eventRef", op.eventRef?.value).put("due", op.due).put("createdAt", op.createdAt).toString()
        is ChangeOperation.Attach -> JSONObject().put("kind", "Attach").put("itemId", op.itemId).put("eventRef", op.eventRef?.value).toString()
        is ChangeOperation.SoftDelete -> JSONObject().put("kind", "SoftDelete").put("itemId", op.itemId).put("deletedAt", op.deletedAt).toString()
        is ChangeOperation.RenameEvent -> JSONObject().put("kind", "RenameEvent").put("eventId", op.eventId).put("title", op.title).toString()
        is ChangeOperation.MergeItem -> JSONObject().put("kind", "MergeItem").put("sourceIds", JSONArray(op.sourceIds)).put("title", op.title).put("due", op.due).put("createdAt", op.createdAt).toString()
        is ChangeOperation.MergeEvent -> JSONObject().put("kind", "MergeEvent").put("sourceIds", JSONArray(op.sourceIds)).put("title", op.title).put("createdAt", op.createdAt).toString()
        is ChangeOperation.SplitEvent -> JSONObject().put("kind", "SplitEvent").put("eventId", op.eventId).toString()
    }

    private fun decode(s: String): ChangeOperation {
        val j = JSONObject(s)
        return when (j.getString("kind")) {
            "CreateEvent" -> ChangeOperation.CreateEvent(j.getString("title"), j.getString("createdAt"), j.optString("category").takeIf(String::isNotEmpty))
            "CreateItem" -> ChangeOperation.CreateItem(j.getString("title"), j.optString("eventRef").takeIf(String::isNotEmpty)?.let(::EventRef), j.getString("due"), j.getString("createdAt"))
            "Attach" -> ChangeOperation.Attach(j.getLong("itemId"), j.optString("eventRef").takeIf(String::isNotEmpty)?.let(::EventRef))
            "SoftDelete" -> ChangeOperation.SoftDelete(j.getLong("itemId"), j.getString("deletedAt"))
            "RenameEvent" -> ChangeOperation.RenameEvent(j.getLong("eventId"), j.getString("title"))
            "MergeItem" -> ChangeOperation.MergeItem(j.getJSONArray("sourceIds").let { a -> (0 until a.length()).map(a::getLong) }, j.getString("title"), j.getString("due"), j.getString("createdAt"))
            "MergeEvent" -> ChangeOperation.MergeEvent(j.getJSONArray("sourceIds").let { a -> (0 until a.length()).map(a::getLong) }, j.getString("title"), j.getString("createdAt"))
            "SplitEvent" -> ChangeOperation.SplitEvent(j.getLong("eventId"))
            else -> error("Unknown operation")
        }
    }

    private fun loadOps(db: SQLiteDatabase, tid: String): List<ChangeOperation> = db.rawQuery("SELECT forward_args FROM change_operation WHERE transaction_id=? ORDER BY seq", arrayOf(tid)).use { c -> buildList { while (c.moveToNext()) add(decode(c.getString(0))) } }
    private fun statusOf(db: SQLiteDatabase, tid: String): Status = db.rawQuery("SELECT status FROM change_transaction WHERE id=?", arrayOf(tid)).use { c -> require(c.moveToFirst()) { "Unknown transaction" }; when (c.getString(0)) { "proposed" -> Status.PROPOSED; "applied" -> Status.APPLIED; "rolled_back" -> Status.ROLLED_BACK; else -> Status.STALE } }
    private fun resolveEvent(ref: EventRef?, staged: Map<String, Long>): Long? = ref?.let { staged[it.value] ?: it.value.toLongOrNull() ?: error("Unknown event reference") }
    private fun describe(
        op: ChangeOperation,
        rows: Map<String, String>,
        stagedEvents: Map<String, String>,
    ): String {
        fun title(table: String, id: Long): String = rows["$table:$id"]
            ?.takeUnless { it == "<missing>" }
            ?.let { nullableString(JSONObject(it), "title") }
            ?.let { "\"$it\" (#$id)" } ?: "#$id"
        fun destination(ref: EventRef): String = stagedEvents[ref.value]?.let { "\"$it\" (new event)" }
            ?: ref.value.toLongOrNull()?.let { title("event", it) }
            ?: ref.value
        return when (op) {
            is ChangeOperation.CreateEvent -> "Create event: ${op.title}"
            is ChangeOperation.CreateItem -> "Create item: ${op.title}, due ${op.due}" +
                (op.eventRef?.let { " in ${destination(it)}" } ?: "")
            is ChangeOperation.Attach -> op.eventRef?.let {
                "Move item ${title("item", op.itemId)} to event ${destination(it)}"
            } ?: "Remove item ${title("item", op.itemId)} from its event"
            is ChangeOperation.SoftDelete -> "Delete item ${title("item", op.itemId)}"
            is ChangeOperation.RenameEvent -> "Rename event ${title("event", op.eventId)} to \"${op.title}\""
            is ChangeOperation.MergeItem -> "Merge items ${op.sourceIds.joinToString { title("item", it) }} into \"${op.title}\", due ${op.due}"
            is ChangeOperation.MergeEvent -> "Merge events ${op.sourceIds.joinToString { title("event", it) }} and move their items into \"${op.title}\""
            is ChangeOperation.SplitEvent -> {
                val (sources, _) = splitMembership(JSONObject(checkNotNull(rows["event:${op.eventId}"])))
                "Split event ${title("event", op.eventId)} and return items to ${sources.joinToString { title("event", it) }}"
            }
        }
    }
    private fun sha256(value:String):String=MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8)).joinToString(""){"%02x".format(it)}
    private fun rowJson(db:SQLiteDatabase,table:String,id:Long):JSONObject?=db.rawQuery("SELECT * FROM $table WHERE id=?",arrayOf(id.toString())).use{if(it.moveToFirst()) cursorJson(it) else null}
    private fun cursorJson(c:Cursor):JSONObject=JSONObject().also{j->for(i in 0 until c.columnCount) when(c.getType(i)){Cursor.FIELD_TYPE_NULL->j.put(c.getColumnName(i),JSONObject.NULL);Cursor.FIELD_TYPE_INTEGER->j.put(c.getColumnName(i),c.getLong(i));Cursor.FIELD_TYPE_FLOAT->j.put(c.getColumnName(i),c.getDouble(i));else->j.put(c.getColumnName(i),c.getString(i))}}
    private fun rowEquals(a:JSONObject?,b:JSONObject?):Boolean=a?.toString()==b?.toString()
    private fun nullableLong(j:JSONObject,key:String):Long?=if(!j.has(key)||j.isNull(key))null else j.getLong(key)
    private fun nullableString(j:JSONObject,key:String):String?=if(!j.has(key)||j.isNull(key))null else j.getString(key)
    private fun replaceRow(db:SQLiteDatabase,table:String,row:JSONObject){val values=ContentValues();val keys=row.keys();while(keys.hasNext()){val key=keys.next();val v=row.get(key);when(v){JSONObject.NULL->values.putNull(key);is Number->values.put(key,v.toLong());is Boolean->values.put(key,if(v)1 else 0);else->values.put(key,v.toString())}};check(db.update(table,values,"id=?",arrayOf(row.getLong("id").toString()))==1)}
    private fun itemIdsForEvent(db:SQLiteDatabase,eventId:Long):Set<Long> = db.rawQuery("SELECT id FROM item WHERE event_id=?",arrayOf(eventId.toString())).use{c->buildSet{while(c.moveToNext())add(c.getLong(0))}}
    private fun reminderItemIdsForEvent(db:SQLiteDatabase,eventId:Long):Set<Long> = db.rawQuery("SELECT id FROM item WHERE event_id=? AND type IN ('task','schedule')",arrayOf(eventId.toString())).use{c->buildSet{while(c.moveToNext())add(c.getLong(0))}}
    private fun refreshTouchedReminders(db: SQLiteDatabase, ids: Set<Long>) {
        if (ids.isEmpty()) return
        check(db.inTransaction())
        val now = System.currentTimeMillis()
        ids.forEach { ReminderStore.record(db, it, now) }
        ReminderRecoveryStore.recordRestore(db, ids)
    }
    override fun close() { helper.close() }

    private companion object {
        val PROCESS_LIFECYCLE_ID: String = UUID.randomUUID().toString()
    }
}
