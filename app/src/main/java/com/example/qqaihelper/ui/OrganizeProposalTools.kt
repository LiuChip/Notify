package com.example.qqaihelper.ui

import android.icu.lang.UCharacter
import android.icu.text.BreakIterator
import com.example.qqaihelper.agent.AgentPermission
import com.example.qqaihelper.agent.AgentTool
import com.example.qqaihelper.agent.ChangeOperation
import com.example.qqaihelper.agent.EventRef
import com.example.qqaihelper.agent.PythonCreateEventTool
import com.example.qqaihelper.agent.PythonEventReader
import com.example.qqaihelper.agent.PythonItemReader
import com.example.qqaihelper.agent.PythonStageOperation
import com.example.qqaihelper.agent.RunPhase
import com.example.qqaihelper.agent.ToolCatalog
import com.example.qqaihelper.data.AppGraph
import com.example.qqaihelper.data.Item
import com.example.qqaihelper.data.ItemType
import com.example.qqaihelper.data.ScheduleTime
import org.json.JSONArray
import org.json.JSONObject

/** Task 21 integration subset. Unimplemented Task 22 tools are not advertised or dispatched. */
@OptIn(ExperimentalStdlibApi::class)
internal class OrganizeProposalTools(
    private val graph: AppGraph,
    private val permission: AgentPermission,
    private val pythonCreateEvent: PythonCreateEventTool? = null,
    private val pythonEventReader: PythonEventReader? = null,
    private val pythonItemReader: PythonItemReader? = null,
    private val pythonStage: PythonStageOperation? = null
) {
    private enum class Tool(val wire: String, val arguments: String, val help: String) {
        EVENTS("list_events", "{}", "List events with IDs, titles, status, and child counts"),
        ITEMS("query_effective_items", "{}", "List effective items with IDs, titles, event IDs and due times"),
        LIST_ITEMS("list_items", "{event_id?:integer|null,type?:string,done?:boolean}", "List items including visible history; null event_id selects ungrouped items"),
        SIMILAR("get_similar_items", "{item_id:integer}", "Suggest similar visible items by title, keywords and due time; does not change items"),
        CREATE("create_event", "{title:string}", "Propose creating an event; returns event_ref for attach_item"),
        RENAME("rename_event", "{event_id:integer,title:string}", "Propose renaming an existing event"),
        ATTACH("attach_item", "{item_id:integer,event_id:integer} or {item_id:integer,event_ref:string}", "Propose placing an item in an existing or newly proposed event"),
        DETACH("detach_item", "{item_id:integer}", "Propose removing an item from its event, without deleting it"),
        DELETE("delete_items", "{ids:integer[]}", "Propose soft-deleting one or more items; the user must confirm"),
        MERGE_ITEMS("merge_items", "{ids:integer[],title:string}", "Propose combining at least two memos while retaining the original rows"),
        MERGE_EVENTS("merge_events", "{ids:integer[],title:string}", "Propose combining events and moving their items; submit as the only change in this proposal"),
        SPLIT_EVENT("split_event", "{event_id:integer}", "Propose restoring the original groups of a merged event; submit as the only change in this proposal")
    }

    // AgentLoop serializes proposal lifetimes; only its trusted lifecycle callback sets this ID.
    @Volatile private var activeId: String? = null
    fun begin(id: String) { check(activeId == null); activeId = id }
    fun finish(id: String) { if (activeId == id) activeId = null }

    val catalog = ToolCatalog(Tool.entries.map { tool ->
        object : AgentTool {
            override val name = tool.wire
            override val arguments = tool.arguments
            override val description = tool.help
            override suspend fun execute(args: JSONObject): JSONObject =
                dispatch(checkNotNull(activeId) { "No active calendar proposal" }, name, args)
        }
    }, permission)

    private suspend fun record(id: String, operation: ChangeOperation): EventRef? {
        val store = graph.changeTransactions
        store.requireSafeGrouping(operation)
        val stage = pythonStage ?: return store.record(id, operation)
        val request = store.prepareStage(id, operation)
        stage.append(graph.databaseFile, request.transactionId, request.lifecycleId, request.sequence, request.payload)
        return store.adoptStage(request, operation)
    }

    suspend fun readEffectiveItems(): JSONObject {
        val now = graph.clock.now()
        return pythonItemReader?.queryEffective(now)
            ?: itemResults(graph.items.queryEffective(now), includeRecurrence = true)
    }

    suspend fun dispatch(id: String, name: String, args: JSONObject): JSONObject {
        permission.require(name, RunPhase.PROPOSE)
        return when (Tool.entries.single { it.wire == name }) {
            Tool.EVENTS -> {
                args.requireKeys()
                pythonEventReader?.listEvents() ?: JSONObject().put("events", JSONArray(graph.events.listWithSummary().map {
                    JSONObject().put("id", it.id).put("title", it.title).put("status", it.status)
                        .put("item_count", it.itemCount).put("schedule_count", it.scheduleCount)
                        .put("task_count", it.taskCount).put("task_done", it.taskDone).put("task_open", it.taskOpen)
                }))
            }
            Tool.ITEMS -> {
                args.requireKeys()
                readEffectiveItems()
            }
            Tool.LIST_ITEMS -> {
                require(args.keys().asSequence().all { it in setOf("event_id", "type", "done") })
                val hasEvent = args.has("event_id")
                val ungrouped = hasEvent && args.isNull("event_id")
                val eventId = if (hasEvent && !ungrouped) args.id("event_id") else null
                val type = if (args.has("type")) {
                    val value = args.get("type") as? String ?: error("Expected item type")
                    requireNotNull(ItemType.entries.firstOrNull { it.name.equals(value, ignoreCase = true) }) {
                        "Expected schedule, task, or memo"
                    }
                } else null
                val done = if (args.has("done")) args.get("done") as? Boolean ?: error("Expected boolean done") else null
                pythonItemReader?.listVisible(args) ?: itemResults(graph.items.listVisible(eventId, ungrouped, type, done))
            }
            Tool.SIMILAR -> {
                args.requireKeys("item_id")
                val id = args.validItemId()
                pythonItemReader?.findSimilar(id) ?: itemResults(similarItems(checkNotNull(graph.items.get(id))))
            }
            Tool.CREATE -> {
                args.requireKeys("title")
                val rawTitle = args.get("title") as? String ?: error("Invalid event title")
                val title = pythonCreateEvent?.proposeTitle(rawTitle) ?: args.title()
                val ref = checkNotNull(record(id, ChangeOperation.CreateEvent(title, ScheduleTime.iso(graph.clock.now()))))
                JSONObject().put("event_ref", ref.value)
            }
            Tool.RENAME -> {
                args.requireKeys("event_id", "title")
                val event = args.id("event_id")
                require(graph.events.get(event) != null)
                val title = args.title()
                val proposedTitle = pythonCreateEvent?.proposeRename(event, title) ?: title
                record(id, ChangeOperation.RenameEvent(event, proposedTitle))
                JSONObject().put("staged", true)
            }
            Tool.ATTACH -> {
                val staged = args.has("event_ref")
                args.requireKeys("item_id", if (staged) "event_ref" else "event_id")
                val item = args.validItemId()
                val ref = if (staged) {
                    val value = args.get("event_ref") as? String ?: error("Invalid event reference")
                    require(value.startsWith("$id:") && value.substringAfter(':').toIntOrNull()?.let { it > 0 } == true)
                    // Store independently checks that the staged event was actually created before this operation.
                    pythonCreateEvent?.validateGrouping("attach_item", mapOf("item_id" to item, "event_ref" to value))
                    EventRef(value)
                } else {
                    val event = args.id("event_id")
                    require(graph.events.get(event) != null)
                    pythonCreateEvent?.validateGrouping("attach_item", mapOf("item_id" to item, "event_id" to event))
                    EventRef(event.toString())
                }
                record(id, ChangeOperation.Attach(item, ref))
                JSONObject().put("staged", true)
            }
            Tool.DETACH -> {
                args.requireKeys("item_id")
                val item = args.validItemId()
                pythonCreateEvent?.validateGrouping("detach_item", mapOf("item_id" to item))
                record(id, ChangeOperation.Attach(item, null))
                JSONObject().put("staged", true)
            }
            Tool.DELETE -> {
                args.requireKeys("ids")
                val items = args.availableItems(minimum = 1)
                pythonCreateEvent?.validateDelete(items.map { it.id })
                val deletedAt = ScheduleTime.iso(graph.clock.now())
                items.forEach { record(id, ChangeOperation.SoftDelete(it.id, deletedAt)) }
                JSONObject().put("staged_count", items.size)
            }
            Tool.MERGE_ITEMS -> {
                args.requireKeys("ids", "title")
                val items = args.availableItems(minimum = 2)
                    .sortedWith(compareBy({ it.due }, { it.id }))
                require(items.all { it.type == com.example.qqaihelper.data.ItemType.MEMO }) {
                    "Only memos can be merged without losing task or schedule semantics"
                }
                val itemIds = items.map { it.id }
                val title = args.title()
                pythonCreateEvent?.validateMerge("merge_items", itemIds, title)
                val createdAt = ScheduleTime.iso(graph.clock.now())
                record(id, ChangeOperation.MergeItem(itemIds, title, items.first().due, createdAt))
                JSONObject().put("staged", true)
            }
            Tool.MERGE_EVENTS -> {
                args.requireKeys("ids", "title")
                val ids = args.distinctIds(minimum = 2)
                require(ids.all { graph.events.get(it) != null }) { "Unavailable event ID" }
                val title = args.title()
                pythonCreateEvent?.validateMerge("merge_events", ids, title)
                record(id, ChangeOperation.MergeEvent(ids, title, ScheduleTime.iso(graph.clock.now())))
                JSONObject().put("staged", true)
            }
            Tool.SPLIT_EVENT -> {
                args.requireKeys("event_id")
                val event = args.id("event_id")
                require(graph.events.get(event)?.mergedFrom != null) { "Event has no merge history" }
                pythonCreateEvent?.validateSplit(event)
                record(id, ChangeOperation.SplitEvent(event))
                JSONObject().put("staged", true)
            }
        }
    }

    private fun similarItems(source: Item): List<Item> {
        val sourceTitle = UCharacter.foldCase(source.title.trim(), true)
        val titleWords = words(sourceTitle)
        val contentWords = words(source.content.orEmpty())
        val sourceDue = dueMillis(source)
        return graph.items.listVisible(null, false, source.type, null)
            .asSequence()
            .filter { it.id != source.id }
            .mapNotNull { item ->
                val title = UCharacter.foldCase(item.title.trim(), true)
                val textScore = (if (sourceTitle.isNotEmpty() && title == sourceTitle) 4.0 else 0.0) +
                    2 * overlap(titleWords, words(title)) + overlap(contentWords, words(item.content.orEmpty()))
                if (textScore == 0.0) return@mapNotNull null
                val due = dueMillis(item)
                val daysApart = if (sourceDue != null && due != null) {
                    kotlin.math.abs(sourceDue.toDouble() - due) / 86_400_000.0
                } else Double.POSITIVE_INFINITY
                item to (textScore + 0.5 / (1 + daysApart))
            }
            .sortedWith(compareByDescending<Pair<Item, Double>> { it.second }.thenBy { it.first.id })
            .map { it.first }
            .toList()
    }

    private fun dueMillis(item: Item): Long? {
        val value = item.nextOccurrence ?: item.dueAt ?: return null
        return try { ScheduleTime.epoch(value) } catch (_: java.time.DateTimeException) { null }
    }

    private fun words(value: String): Set<String> {
        val normalized = UCharacter.foldCase(value, true)
        val iterator = BreakIterator.getWordInstance(java.util.Locale.ROOT)
        iterator.setText(normalized)
        return buildSet {
            var start = iterator.first()
            var end = iterator.next()
            while (end != BreakIterator.DONE) {
                val word = normalized.substring(start, end)
                if (word.codePoints().anyMatch(Character::isLetterOrDigit)) add(word)
                start = end
                end = iterator.next()
            }
        }
    }

    private fun overlap(left: Set<String>, right: Set<String>): Double {
        val shared = left.count { it in right }
        return if (shared == 0) 0.0 else shared.toDouble() / (left.size + right.size - shared)
    }

    private fun itemResults(items: List<Item>, includeRecurrence: Boolean = false): JSONObject =
        JSONObject().put("items", JSONArray(items.map { item ->
                JSONObject().put("id", item.id).put("title", item.title).put("event_id", item.eventId ?: JSONObject.NULL)
                .put("due", item.dueAt ?: JSONObject.NULL).put("type", item.type.name).put("done", item.done).apply {
                    if (includeRecurrence) {
                        put("next_occurrence", item.nextOccurrence ?: JSONObject.NULL)
                        put("rrule", item.rrule ?: JSONObject.NULL)
                    }
                }
        }))

    private fun JSONObject.distinctIds(minimum: Int): List<Long> {
        val values = getJSONArray("ids")
        val ids = (0 until values.length()).map { index ->
            when (val value = values.get(index)) {
                is Int -> value.toLong()
                is Long -> value
                else -> error("Invalid schedule ID")
            }.also { require(it > 0) }
        }
        require(ids.size >= minimum && ids.distinct().size == ids.size) { "Expected distinct IDs" }
        return ids
    }

    private fun JSONObject.availableItems(minimum: Int): List<Item> =
        distinctIds(minimum).map { id ->
            requireNotNull(graph.items.get(id)?.takeIf { it.deletedAt == null && it.mergedInto == null }) {
                "Unavailable item ID"
            }
        }

    private fun JSONObject.requireKeys(vararg expected: String) = require(keys().asSequence().toSet() == expected.toSet())
    private fun JSONObject.title(): String = (get("title") as? String)?.trim()
        ?.takeIf { it.isNotEmpty() && it.length <= 200 && it.none(Char::isISOControl) }
        ?: error("Invalid event title")
    private fun JSONObject.id(key: String): Long = when (val value = get(key)) {
        is Int -> value.toLong()
        is Long -> value
        else -> error("Invalid schedule ID")
    }.also { require(it > 0) }
    private fun JSONObject.validItemId(): Long = id("item_id").also { id ->
        require(graph.items.get(id)?.let { it.deletedAt == null && it.mergedInto == null } == true)
    }
}
