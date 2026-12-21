package com.example.qqaihelper.data

interface Clock {
    fun now(): Long
}

enum class ItemType { SCHEDULE, TASK, MEMO }

/** Stable product vocabulary. Database rows keep legacy schedule/memo values for compatibility. */
enum class DomainItemType { TASK, EVENT, NOTE }

fun ItemType.toDomainType(): DomainItemType = when (this) {
    ItemType.TASK -> DomainItemType.TASK
    ItemType.SCHEDULE -> DomainItemType.EVENT
    ItemType.MEMO -> DomainItemType.NOTE
}

fun DomainItemType.toStorageType(): ItemType = when (this) {
    DomainItemType.TASK -> ItemType.TASK
    DomainItemType.EVENT -> ItemType.SCHEDULE
    DomainItemType.NOTE -> ItemType.MEMO
}
enum class InputSource { NOTIFICATION, TEXT, DOCUMENT }
enum class Action { CREATE, UPDATE, IGNORE }
enum class NotificationChangeKind { ADD, SUPPLEMENT, REPLACE, RESCHEDULE, CANCEL }

data class Decision(
    val action: Action,
    val targetEventId: Long?,
    val confidence: Double,
    val reason: String,
    val title: String?,
    val dueText: String?,
    val type: ItemType?,
    val content: String?,
    val dueRaw: String?,
    val targetItemId: Long? = null,
    val changeKind: NotificationChangeKind? = null,
    /** Inclusive event window, ending at dueText. Only supplied by the notification contract. */
    val windowStart: String? = null,
)

data class AnalysisRequest(
    val source: InputSource,
    val rawContent: String,
    val sourceApp: String?,
    val sourceSender: String?,
    val documentUri: String?
)

data class AnalysisResult(
    val decision: Decision,
    val itemIds: List<Long>,
    val draftId: Long?
)

data class Event(
    val id: Long,
    val title: String,
    val category: String?,
    val status: String,
    val startAt: String?,
    val endAt: String?,
    val mergedFrom: String?,
    val createdAt: String,
    val updatedAt: String?
)

data class Item(
    val id: Long,
    val eventId: Long?,
    val type: ItemType,
    val title: String,
    val due: String,
    val dueInferred: Boolean,
    val dueRaw: String?,
    val nextOccurrence: String?,
    val rrule: String?,
    val done: Boolean,
    val content: String?,
    val sourceItems: String?,
    val mergedInto: Long?,
    val deletedAt: String?,
    val sourceApp: String?,
    val sourceSender: String?,
    val importance: String?,
    val aiCreated: Boolean,
    val createdAt: String,
    val updatedAt: String?,
    /** Nullable domain deadline. [due] remains a legacy compatibility anchor. */
    val dueAt: String? = due,
    val parentId: Long? = null,
    val sortOrder: Int = 0
)

/** User-visible audit entry for an item's source and change history. */
data class ItemChangeHistory(
    val id: Long,
    val itemId: Long,
    val action: String,
    val beforeJson: String?,
    val afterJson: String?,
    val source: String?,
    val actor: String?,
    val createdAt: String
)

/** Canonical domain view used by new code and migrations. */
data class DomainItem(
    val id: Long,
    val type: DomainItemType,
    val title: String,
    val startAt: String? = null,
    val endAt: String? = null,
    val dueAt: String? = null,
    val recurrence: String? = null,
    val done: Boolean = false,
    val reminderAt: String? = null,
    val source: InputSource? = null,
    val draft: Boolean = false,
    val deletedAt: String? = null,
    val parentId: Long? = null,
    val sortOrder: Int = 0
)

fun Item.toDomainItem(event: Event? = null): DomainItem = DomainItem(
    id = id,
    type = type.toDomainType(),
    title = title,
    startAt = event?.startAt,
    endAt = event?.endAt,
    dueAt = dueAt,
    recurrence = rrule,
    done = done,
    reminderAt = null,
    source = sourceApp?.let { InputSource.NOTIFICATION },
    deletedAt = deletedAt,
    parentId = parentId,
    sortOrder = sortOrder
)

/** UTC timestamps have fixed width. A recurring task uses its next occurrence. */
internal fun Item.isOverdueTask(nowIso: String): Boolean =
    type == ItemType.TASK && !done && !dueInferred && dueAt != null && (nextOccurrence ?: dueAt) < nowIso
