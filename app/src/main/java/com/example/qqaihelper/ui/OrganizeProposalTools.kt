package com.example.qqaihelper.ui

import com.example.qqaihelper.agent.AgentPermission
import com.example.qqaihelper.agent.AgentTool
import com.example.qqaihelper.agent.ChangeOperation
import com.example.qqaihelper.agent.EventRef
import com.example.qqaihelper.agent.RunPhase
import com.example.qqaihelper.agent.ToolCatalog
import com.example.qqaihelper.data.AppGraph
import com.example.qqaihelper.data.ScheduleTime
import org.json.JSONArray
import org.json.JSONObject

/** Task 21 integration subset. Unimplemented Task 22 tools are not advertised or dispatched. */
@OptIn(ExperimentalStdlibApi::class)
internal class OrganizeProposalTools(private val graph: AppGraph, private val permission: AgentPermission) {
    private enum class Tool(val wire: String, val arguments: String, val help: String) {
        EVENTS("list_events", "{}", "List events with IDs and titles"),
        ITEMS("query_effective_items", "{}", "List effective items with IDs, titles, event IDs and due times"),
        CREATE("create_event", "{title:string}", "Propose creating an event; returns event_ref for attach_item"),
        RENAME("rename_event", "{event_id:integer,title:string}", "Propose renaming an existing event"),
        ATTACH("attach_item", "{item_id:integer,event_id:integer} or {item_id:integer,event_ref:string}", "Propose placing an item in an existing or newly proposed event"),
        DETACH("detach_item", "{item_id:integer}", "Propose removing an item from its event, without deleting it"),
        DELETE("delete_items", "{ids:integer[]}", "Propose soft-deleting one or more items; the user must confirm")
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

    fun dispatch(id: String, name: String, args: JSONObject): JSONObject {
        permission.require(name, RunPhase.PROPOSE)
        val store = graph.changeTransactions
        return when (Tool.entries.single { it.wire == name }) {
            Tool.EVENTS -> {
                args.requireKeys()
                JSONObject().put("events", JSONArray(graph.events.listWithSummary().map {
                    JSONObject().put("id", it.id).put("title", it.title).put("status", it.status)
                }))
            }
            Tool.ITEMS -> {
                args.requireKeys()
                JSONObject().put("items", JSONArray(graph.items.queryEffective(graph.clock.now()).map {
                    JSONObject().put("id", it.id).put("title", it.title).put("event_id", it.eventId ?: JSONObject.NULL)
                        .put("due", it.due).put("type", it.type.name)
                }))
            }
            Tool.CREATE -> {
                args.requireKeys("title")
                val ref = checkNotNull(store.record(id, ChangeOperation.CreateEvent(args.title(), ScheduleTime.iso(graph.clock.now()))))
                JSONObject().put("event_ref", ref.value)
            }
            Tool.RENAME -> {
                args.requireKeys("event_id", "title")
                val event = args.id("event_id")
                require(graph.events.get(event) != null)
                store.record(id, ChangeOperation.RenameEvent(event, args.title()))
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
                    EventRef(value)
                } else {
                    val event = args.id("event_id")
                    require(graph.events.get(event) != null)
                    EventRef(event.toString())
                }
                store.record(id, ChangeOperation.Attach(item, ref))
                JSONObject().put("staged", true)
            }
            Tool.DETACH -> {
                args.requireKeys("item_id")
                store.record(id, ChangeOperation.Attach(args.validItemId(), null))
                JSONObject().put("staged", true)
            }
            Tool.DELETE -> {
                args.requireKeys("ids")
                val values = args.getJSONArray("ids")
                val ids = (0 until values.length()).map { index ->
                    val itemId = when (val value = values.get(index)) {
                        is Int -> value.toLong()
                        is Long -> value
                        else -> error("Invalid schedule ID")
                    }
                    require(itemId > 0 && graph.items.get(itemId)?.let {
                        it.deletedAt == null && it.mergedInto == null
                    } == true) { "Unavailable item ID" }
                    itemId
                }
                require(ids.isNotEmpty() && ids.distinct().size == ids.size) { "Expected distinct item IDs" }
                val deletedAt = ScheduleTime.iso(graph.clock.now())
                ids.forEach { store.record(id, ChangeOperation.SoftDelete(it, deletedAt)) }
                JSONObject().put("staged_count", ids.size)
            }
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
