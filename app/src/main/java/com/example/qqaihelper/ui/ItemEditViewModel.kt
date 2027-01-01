package com.example.qqaihelper.ui

import android.database.sqlite.SQLiteConstraintException
import android.os.Bundle
import org.json.JSONObject
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.qqaihelper.ai.DecisionParseException
import com.example.qqaihelper.ai.DecisionParser
import com.example.qqaihelper.data.Action
import com.example.qqaihelper.data.AppGraph
import com.example.qqaihelper.data.DraftEntry
import com.example.qqaihelper.data.EventSummary
import com.example.qqaihelper.data.InputSource
import com.example.qqaihelper.data.Item
import com.example.qqaihelper.data.ItemChangeHistory
import com.example.qqaihelper.data.ItemType
import com.example.qqaihelper.data.NotificationChangeKind
import com.example.qqaihelper.data.RecurrenceCalculator
import com.example.qqaihelper.data.ScheduleTime
import com.example.qqaihelper.data.inTransaction
import com.example.qqaihelper.reminder.ReminderScheduler
import com.example.qqaihelper.reminder.ReminderRecurrence
import com.example.qqaihelper.reminder.ReminderStore
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeParseException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class ItemEditViewModel(
    private val graph: AppGraph,
    private val itemId: Long,
    private val savedState: SavedStateHandle,
    private val zone: ZoneId = ZoneId.systemDefault(),
    private val sourceDraftId: Long? = null,
    private val selectedTargetId: Long? = null,
    initialEventId: Long? = null,
    initialDraft: Draft? = null,
) : ViewModel() {
    data class Draft(
        val title: String,
        val type: ItemType,
        val due: Long?,
        val dueInferred: Boolean,
        val eventId: Long?,
        val content: String,
        val reminderAt: Long? = null,
        val reminderFrequency: String = "ONCE"
    )

    data class EventMove(val from: Long?, val to: Long?)

    data class State(
        val draft: Draft? = null,
        val events: List<EventSummary> = emptyList(),
        val dueRaw: String? = null,
        val error: Error? = null,
        val saving: Boolean = false,
        val saved: Boolean = false,
        val persistedTitle: String? = null,
        val reminderFailed: Boolean = false,
        val savedItemId: Long? = null,
        val savedMove: EventMove? = null,
        val deletedItemId: Long? = null,
        val windowStart: Long? = null,
        val createsEventByDefault: Boolean = false,
        val reminders: List<ReminderStore.Reminder> = emptyList(),
        val sourceApp: String? = null,
        val sourceSender: String? = null,
        val changeHistory: List<ItemChangeHistory> = emptyList(),
        val changeKind: NotificationChangeKind? = null,
        val changeTarget: Item? = null,
    ) {
        val deleted: Boolean get() = deletedItemId != null
    }

    enum class Error { UNAVAILABLE, INVALID_PROPOSAL, LOAD, TITLE, DUE, PAST, EVENT, CONFLICT, RECURRENCE, REMINDER_REQUIRED, REMINDER_PAST, SAVE, DELETE }
    enum class Shortcut { TODAY, TOMORROW, WEEK, MONTH, SIX_MONTHS }

    private val scheduler = ReminderScheduler(graph.appContextValue)
    private val mutableState = MutableStateFlow(State())
    val state = mutableState.asStateFlow()

    init {
        viewModelScope.launch {
            val loaded = try {
                withContext(Dispatchers.IO) {
                    sourceDraftId?.let { return@withContext loadProposal(it) }
                    if (itemId == 0L) {
                        return@withContext State(
                            draft = initialDraft ?: Draft("", ItemType.SCHEDULE, null, false, initialEventId, ""),
                            events = graph.events.listWithSummary().filter { it.status == "active" },
                        )
                    }
                    val item = graph.items.get(itemId)
                    if (item == null || item.deletedAt != null || item.mergedInto != null) {
                        State(error = Error.UNAVAILABLE)
                    } else {
                        State(
                            draft = item.toDraft(),
                            events = graph.events.listWithSummary().filter { it.status == "active" || it.id == item.eventId },
                            dueRaw = item.dueRaw,
                            persistedTitle = item.title,
                            reminders = ReminderStore.list(graph.helper.readableDatabase, item.id)
                                .filter { it.status in setOf("scheduled", "paused") },
                            sourceApp = item.sourceApp,
                            sourceSender = item.sourceSender,
                            changeHistory = graph.items.changeHistory(item.id),
                        )
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                State(error = Error.LOAD)
            }
            val restoredDraft = savedState.get<Bundle>(DRAFT_KEY)?.toItemEditDraft()
            loaded.draft?.let { baseline ->
                if (restoredDraft == null || !savedState.contains(BASELINE_KEY)) {
                    savedState[BASELINE_KEY] = baseline.toItemDraftBundle()
                }
            }
            val draft = loaded.draft?.let { restoredDraft ?: it }
            val missingGroup = draft?.eventId != null && loaded.events.none { it.id == draft.eventId }
            mutableState.value = loaded.copy(
                draft = draft, error = if (missingGroup) Error.EVENT else loaded.error,
            )
        }
    }

    fun setTitle(title: String) = change { copy(title = title) }
    fun setType(type: ItemType) = change { copy(type = type) }
    fun setEvent(eventId: Long?) = change { copy(eventId = eventId) }
    fun setContent(content: String) = change { copy(content = content) }
    fun setDue(due: Long?) = change { copy(due = due, dueInferred = false) }
    fun setReminderAt(reminderAt: Long?) = change { copy(reminderAt = reminderAt) }
    fun setReminderFrequency(frequency: String) {
        require(frequency in REMINDER_FREQUENCIES)
        change { copy(reminderFrequency = frequency) }
    }

    fun addReminder() = change { copy(reminderAt = null, reminderFrequency = "ONCE") }

    fun cancelReminder(reminderId: Long) {
        viewModelScope.launch {
            val reminder = mutableState.value.reminders.singleOrNull { it.id == reminderId } ?: return@launch
            val (canceled, synchronized) = withContext(Dispatchers.IO) {
                val db = graph.helper.writableDatabase
                val canceled = ReminderStore.get(db, reminderId) == reminder &&
                    ReminderStore.cancel(db, reminderId)
                val synchronized = !canceled || runCatching { scheduler.reconcile(reminder.itemId) }.isSuccess
                canceled to synchronized
            }
            val remaining = withContext(Dispatchers.IO) {
                ReminderStore.list(graph.helper.readableDatabase, reminder.itemId)
                    .filter { it.status in setOf("scheduled", "paused") }
            }
            mutableState.value = mutableState.value.copy(
                reminders = remaining,
                reminderFailed = !canceled || !synchronized,
            )
        }
    }

    fun applyShortcut(shortcut: Shortcut) {
        val today = Instant.ofEpochMilli(graph.clock.now()).atZone(zone).toLocalDate()
        val date = when (shortcut) {
            Shortcut.TODAY -> today
            Shortcut.TOMORROW -> today.plusDays(1)
            Shortcut.WEEK -> today.with(java.time.temporal.TemporalAdjusters.nextOrSame(java.time.DayOfWeek.SUNDAY))
            Shortcut.MONTH -> today.plusMonths(1)
            Shortcut.SIX_MONTHS -> today.plusDays(180)
        }
        setDue(date.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli() - 1)
    }

    fun delete() {
        val current = mutableState.value
        if (itemId <= 0L || current.saving || current.saved || current.deleted || current.draft == null || current.changeTarget != null) return
        mutableState.value = current.copy(saving = true, error = null)
        viewModelScope.launch {
            val result = try {
                withContext(Dispatchers.IO) {
                    val title = current.persistedTitle ?: return@withContext current.copy(error = Error.UNAVAILABLE)
                    if (!graph.items.deleteAvailable(itemId, graph.clock.now(), title)) {
                        return@withContext current.copy(error = Error.UNAVAILABLE)
                    }
                    val reminderFailed = runCatching { scheduler.reconcile(itemId) }.isFailure
                    current.copy(deletedItemId = itemId, reminderFailed = reminderFailed)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                current.copy(error = Error.DELETE)
            }
            mutableState.value = result.copy(saving = false)
        }
    }

    fun save() {
        val current = mutableState.value
        val draft = current.draft ?: return
        if (current.saving || current.saved || current.deleted) return
        val baseline = requireNotNull(savedState.get<Bundle>(BASELINE_KEY)).toItemEditDraft()
        val cancel = current.changeKind == NotificationChangeKind.CANCEL
        if (!cancel && (draft.title.isBlank() || (draft.due == null && draft.type != ItemType.TASK))) {
            mutableState.value = current.copy(error = if (draft.title.isBlank()) Error.TITLE else Error.DUE)
            return
        }
        if (!cancel && draft.type == ItemType.TASK && draft.due == null && current.reminders.none { it.status == "scheduled" } && draft.reminderAt == null) {
            mutableState.value = current.copy(error = Error.REMINDER_REQUIRED)
            return
        }
        val now = graph.clock.now()
        if (draft.reminderAt != null && draft.reminderAt <= now) {
            mutableState.value = current.copy(error = Error.REMINDER_PAST)
            return
        }
        val reminderSpecs = draft.reminderAt?.let { listOf(reminderSpec(draft, it)) }.orEmpty()
        mutableState.value = current.copy(saving = true, error = null)
        viewModelScope.launch {
            val result = try {
                withContext(Dispatchers.IO) {
                    if (current.changeTarget != null) return@withContext saveChange(current, draft, now, reminderSpecs)
                    if (sourceDraftId != null || itemId == 0L) {
                        return@withContext saveNew(current, draft, now, reminderSpecs)
                    }
                    // Read the latest row and write in the same transaction so hidden fields
                    // changed while the editor was open are not overwritten from a stale copy.
                    var move: EventMove? = null
                    val affectedEventIds = graph.items.editAvailable(itemId, now, edit = { item ->
                        val latest = item.toDraft()
                        val mergedTitle = merge(baseline.title, if (draft.title == baseline.title) draft.title else draft.title.trim(), latest.title)
                        val mergedType = merge(baseline.type, draft.type, latest.type)
                        val mergedEvent = merge(baseline.eventId, draft.eventId, latest.eventId)
                        if (mergedEvent != latest.eventId) {
                            requireActiveGroup(mergedEvent)
                            move = EventMove(latest.eventId, mergedEvent)
                        }
                        val mergedContent = merge(baseline.content, draft.content, latest.content)
                        val (due, inferred) = merge(
                            baseline.due to baseline.dueInferred, draft.due to draft.dueInferred,
                            latest.due to latest.dueInferred
                        )
                        val newDue = due?.let(ScheduleTime::iso)
                        val next = if (newDue != item.dueAt) {
                            item.rrule?.let { rule ->
                                val occurrence = try {
                                    due?.let { RecurrenceCalculator.next(now - 1, it, rule, zone) }
                                } catch (_: IllegalArgumentException) {
                                    null
                                } ?: throw EditRejected(Error.RECURRENCE)
                                ScheduleTime.iso(occurrence)
                            }
                        } else item.nextOccurrence
                        item.copy(
                            title = mergedTitle, type = mergedType, eventId = mergedEvent,
                            content = if (item.content.orEmpty() == mergedContent) item.content else mergedContent.ifEmpty { null },
                            // Legacy due is a private anchor when the domain deadline is absent.
                            due = newDue ?: ScheduleTime.iso(now), dueAt = newDue,
                            dueInferred = inferred, nextOccurrence = next
                        )
                    }, reminders = reminderSpecs) ?: return@withContext current.copy(error = Error.UNAVAILABLE)
                    // There is no suspension between commit and this IPC. A lifecycle change
                    // cannot leave an already committed edit waiting for the UI to sync it.
                    val reminderFailed = try {
                        scheduler.reconcile(itemId)
                        affectedEventIds.forEach(scheduler::reconcileEvent)
                        false
                    } catch (_: RuntimeException) {
                        true
                    }
                    current.copy(
                        saved = true, savedItemId = itemId, savedMove = move,
                        reminderFailed = reminderFailed, error = null,
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: EditRejected) {
                current.copy(error = e.error)
            } catch (_: SQLiteConstraintException) {
                current.copy(error = Error.EVENT)
            } catch (_: Exception) {
                current.copy(error = Error.SAVE)
            }
            mutableState.value = result.copy(saving = false)
        }
    }

    private fun loadProposal(id: Long): State {
        val entry = graph.drafts.getPending(id) ?: return State(error = Error.UNAVAILABLE)
        val proposal = entry.editableDecision() ?: return State(error = Error.INVALID_PROPOSAL)
        val events = graph.events.listWithSummary().filter { it.status == "active" }
        val notification = entry.source.equals(InputSource.NOTIFICATION.name, ignoreCase = true)
        val metadata = JSONObject(entry.proposedJson)
        val app = metadata.optString("source_app").takeIf(String::isNotBlank)
        val sender = metadata.optString("source_sender").takeIf(String::isNotBlank)
        val target = proposal.targetEventId?.takeIf { eventId ->
            (proposal.action == Action.UPDATE || !notification) &&
                events.any { it.id == eventId && it.status != "archived" }
        }
        val explicitDue = sequenceOf(proposal.dueText, proposal.dueRaw).filterNotNull()
            .firstNotNullOfOrNull { text ->
                try {
                    if (ScheduleTime.PATTERN.matches(text)) {
                        ScheduleTime.epoch(text).takeIf { ScheduleTime.iso(it) == text }
                    } else null
                } catch (_: DateTimeParseException) {
                    null
                }
            }
        if (notification && proposal.action == Action.UPDATE && proposal.changeKind != null) {
            val targetId = selectedTargetId ?: proposal.targetItemId ?: return State(error = Error.INVALID_PROPOSAL)
            val original = graph.items.queryEffective(graph.clock.now()).singleOrNull { it.id == targetId }
                ?: return State(error = Error.UNAVAILABLE)
            val baseline = original.toDraft()
            val draft = when (proposal.changeKind) {
                NotificationChangeKind.SUPPLEMENT -> {
                    val addition = proposal.content?.takeIf(String::isNotBlank) ?: entry.rawContent
                    if (addition in baseline.content) baseline else baseline.copy(
                        content = listOf(baseline.content, addition).filter(String::isNotBlank).joinToString("\n\n")
                    )
                }
                NotificationChangeKind.RESCHEDULE -> baseline.copy(due = explicitDue, dueInferred = false)
                NotificationChangeKind.REPLACE -> baseline.copy(
                    title = proposal.title?.takeIf(String::isNotBlank) ?: baseline.title,
                    content = proposal.content ?: baseline.content,
                    type = proposal.type ?: baseline.type,
                    due = explicitDue ?: baseline.due,
                    dueInferred = explicitDue == null && baseline.dueInferred,
                )
                else -> baseline
            }
            return State(
                draft = draft, events = events, dueRaw = proposal.dueRaw ?: original.dueRaw,
                sourceApp = app, sourceSender = sender, changeKind = proposal.changeKind, changeTarget = original,
                reminders = ReminderStore.list(graph.helper.readableDatabase, original.id),
                changeHistory = graph.items.changeHistory(original.id),
            )
        }
        val taskWithoutDeadline = explicitDue == null && proposal.type == ItemType.TASK
        val inferred = explicitDue == null && !taskWithoutDeadline
        val rawDue = proposal.dueRaw?.takeIf { it.isNotBlank() }
            ?: if (inferred) proposal.dueText?.takeIf { it.isNotBlank() } ?: entry.rawContent else null
        val due = explicitDue ?: if (taskWithoutDeadline) null else graph.clock.now() + TimeUnit.DAYS.toMillis(180)
        return State(
            draft = Draft(
                proposal.title?.takeIf { it.isNotBlank() } ?: entry.rawContent.take(50),
                proposal.type ?: ItemType.MEMO, due, inferred, target, proposal.content.orEmpty()
            ),
            events = events,
            dueRaw = rawDue,
            windowStart = entry.windowStart(),
            createsEventByDefault = notification || entry.windowStart() != null,
            sourceApp = app, sourceSender = sender,
        )
    }

    private fun saveChange(current: State, draft: Draft, now: Long, reminders: List<ReminderStore.Spec>): State {
        val original = requireNotNull(current.changeTarget)
        val kind = requireNotNull(current.changeKind)
        val cancel = kind == NotificationChangeKind.CANCEL
        val due = draft.due?.let(ScheduleTime::iso)
        val moved = !cancel && due != original.dueAt
        if (!cancel && kind == NotificationChangeKind.RESCHEDULE && due == null) return current.copy(error = Error.DUE)
        if (moved && draft.due != null && draft.due <= now) return current.copy(error = Error.PAST)
        val id = graph.drafts.applyPending(requireNotNull(sourceDraftId), now) {
            if (original !in graph.items.queryEffective(now)) throw EditRejected(Error.CONFLICT)
            val shifted = if (moved && draft.due != null) {
                graph.decisionApplier.shiftedExplicitReminders(original, draft.due, graph.helper.readableDatabase, now)
                    ?: throw EditRejected(Error.RECURRENCE)
            } else emptyList()
            graph.items.applyNotificationChange(
                original.id, kind, current.sourceApp, current.sourceSender, now,
                reminders = shifted + reminders, resetReminders = moved && due != null, reviewed = true
            ) { row ->
                if (cancel) row.copy(deletedAt = ScheduleTime.iso(now)) else row.copy(
                    title = draft.title.trim(), content = draft.content.ifBlank { null }, type = draft.type,
                    due = due ?: row.due, dueAt = due, dueRaw = current.dueRaw, dueInferred = draft.dueInferred,
                    nextOccurrence = if (moved) null else row.nextOccurrence,
                )
            }?.id ?: throw EditRejected(Error.UNAVAILABLE)
        } ?: return current.copy(error = Error.UNAVAILABLE)
        val syncFailed = runCatching { scheduler.reconcile(id) }.isFailure
        return current.copy(saved = true, savedItemId = id, reminderFailed = syncFailed)
    }

    private fun requireActiveGroup(eventId: Long?) {
        if (eventId != null && graph.events.get(eventId)?.status != "active") throw EditRejected(Error.EVENT)
    }

    private fun saveNew(current: State, draft: Draft, now: Long, reminders: List<ReminderStore.Spec>): State {
        // The schedule lists only effective items. Don't accept an already hidden new entry.
        val due = draft.due
        if (sourceDraftId == null && due != null && due < now) return current.copy(error = Error.PAST)
        val title = draft.title.trim()
        val timestamp = ScheduleTime.iso(now)
        var eventId = draft.eventId
        fun createItem(): Long {
            requireActiveGroup(eventId)
            if (eventId == null && current.createsEventByDefault) {
                val start = current.windowStart?.takeIf { due == null || it <= due }
                eventId = graph.events.createManual(title, startAt = start, endAt = start?.let { due }, now = now)
            }
            return graph.items.create(
                Item(
                    id = 0, eventId = eventId, type = draft.type, title = title,
                    due = due?.let(ScheduleTime::iso) ?: timestamp, dueAt = due?.let(ScheduleTime::iso),
                    dueInferred = draft.dueInferred,
                    dueRaw = current.dueRaw, nextOccurrence = null, rrule = null, done = false,
                    content = draft.content.ifBlank { null }, sourceItems = null, mergedInto = null,
                    deletedAt = null, sourceApp = current.sourceApp, sourceSender = current.sourceSender, importance = null,
                    aiCreated = false, createdAt = timestamp, updatedAt = null
                ), now, reminders
            )
        }
        // The group may be archived while the editor is open. Validate in the write transaction.
        val createdItemId = if (sourceDraftId == null) {
            graph.helper.writableDatabase.inTransaction { createItem() }
        } else {
            graph.drafts.applyPending(sourceDraftId, now) { createItem() }
                ?: return current.copy(error = Error.UNAVAILABLE)
        }
        val reminderFailed = try {
            scheduler.reconcile(createdItemId)
            eventId?.let(scheduler::reconcileEvent)
            false
        } catch (_: RuntimeException) {
            true
        }
        return current.copy(saved = true, savedItemId = createdItemId, reminderFailed = reminderFailed)
    }

    private fun change(transform: Draft.() -> Draft) {
        val current = mutableState.value
        if (current.saving || current.saved || current.deleted) return
        val updated = current.draft?.transform() ?: return
        if (updated == current.draft) return
        savedState[DRAFT_KEY] = updated.toItemDraftBundle()
        mutableState.value = current.copy(draft = updated, error = null)
    }

    private fun <T> merge(baseline: T, draft: T, latest: T): T = when {
        draft == baseline -> latest
        latest == baseline || latest == draft -> draft
        else -> throw EditRejected(Error.CONFLICT)
    }

    private fun Item.toDraft() = Draft(title, type, dueAt?.let(ScheduleTime::epoch), dueInferred, eventId, content.orEmpty())

    private fun reminderSpec(draft: Draft, at: Long): ReminderStore.Spec {
        val zoned = Instant.ofEpochMilli(at).atZone(zone)
        val rule = when (draft.reminderFrequency) {
            "DAILY" -> "FREQ=DAILY"
            "WEEKLY" -> ReminderRecurrence.weeklyRule(zoned.toLocalDate())
            "MONTHLY" -> ReminderRecurrence.monthlyRule(zoned.toLocalDate())
            else -> null
        }
        return ReminderStore.Spec(ScheduleTime.iso(at), recurrenceRule = rule, localTime = rule?.let { zoned.toLocalTime().toString() })
    }

    private class EditRejected(val error: Error) : Exception()

    private companion object {
        const val DRAFT_KEY = "item_edit_draft"
        const val BASELINE_KEY = "item_edit_baseline"
        val REMINDER_FREQUENCIES = setOf("ONCE", "DAILY", "WEEKLY", "MONTHLY")
    }
}

internal fun ItemEditViewModel.Draft.toItemDraftBundle() = Bundle().apply {
    putString("title", title)
    putString("type", type.name)
    due?.let { putLong("due", it) }
    putBoolean("inferred", dueInferred)
    eventId?.let { putLong("event", it) }
    putString("content", content)
    reminderAt?.let { putLong("reminder_at", it) }
    putString("reminder_frequency", reminderFrequency)
}

internal fun Bundle.toItemEditDraft() = ItemEditViewModel.Draft(
    title = getString("title").orEmpty(),
    type = ItemType.valueOf(requireNotNull(getString("type"))),
    due = getLong("due").takeIf { containsKey("due") },
    dueInferred = getBoolean("inferred"),
    eventId = getLong("event").takeIf { containsKey("event") },
    content = getString("content").orEmpty(),
    reminderAt = getLong("reminder_at").takeIf { containsKey("reminder_at") },
    reminderFrequency = getString("reminder_frequency") ?: "ONCE"
)

// all_day_start is local draft metadata, not part of the model's Decision contract.
private fun DraftEntry.windowStart(): Long? = runCatching {
    ScheduleTime.epoch(JSONObject(proposedJson).getString("all_day_start"))
}.getOrNull()

internal fun DraftEntry.editableDecision() = try {
    val decision = JSONObject(proposedJson).apply {
        remove("all_day_start")
        remove("source_app")
        remove("source_sender")
        remove("notification_group")
        remove("candidate_index")
        remove("candidate_count")
    }.toString()
    DecisionParser.parse(decision).takeIf {
        it.action != Action.IGNORE && (!it.title.isNullOrBlank() || rawContent.isNotBlank())
    }
} catch (_: org.json.JSONException) {
    null
} catch (_: DecisionParseException) {
    null
}
