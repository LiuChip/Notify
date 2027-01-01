package com.example.qqaihelper.agent

import org.json.JSONObject

/** Indices always refer to the original preview, even if some operations are implicit. */
class SelectionConflict(val indices: Set<Int>) : IllegalStateException("Selected calendar rows have changed")

/** Models the dependency from a visible move to a staged group, never the reverse. */
internal class OrganizerSelection(
    tid: String,
    operations: List<ChangeOperation>,
    rows: Map<String, String>,
) {
    private val dependencies = mutableMapOf<Int, Int>()
    val selectable: Set<Int>

    init {
        val creators = mutableMapOf<String, Int>()
        val moves = mutableMapOf<Long, Int>()
        val renames = mutableMapOf<Long, Int>()
        operations.forEachIndexed { i, op ->
            when (op) {
                is ChangeOperation.Attach -> moves[op.itemId] = i
                is ChangeOperation.RenameEvent -> renames[op.eventId] = i
                else -> Unit
            }
        }
        val visible = linkedSetOf<Int>()
        fun row(key: String) = rows[key]?.takeUnless { it == "<missing>" }?.let { JSONObject(it) }
        operations.forEachIndexed { index, operation ->
            val seq = index + 1
            val ref = when (operation) {
                is ChangeOperation.Attach -> operation.eventRef
                is ChangeOperation.CreateItem -> operation.eventRef
                else -> null
            }?.value
            if (ref != null && ref.toLongOrNull() == null) {
                dependencies[seq] = requireNotNull(creators[ref]) { "Unknown or forward group reference" }
            }
            // Present a row's final destination, never an intermediate group that would end up empty.
            val unchanged = when (operation) {
                is ChangeOperation.CreateEvent -> {
                    creators["$tid:$seq"] = seq
                    false
                }
                is ChangeOperation.Attach -> moves[operation.itemId] != index || row("item:${operation.itemId}")?.let {
                    ref == if (it.isNull("event_id")) null else it.getLong("event_id").toString()
                } == true
                is ChangeOperation.RenameEvent -> renames[operation.eventId] != index ||
                    row("event:${operation.eventId}")?.getString("title") == operation.title
                else -> false
            }
            if (!unchanged) visible += seq
        }
        selectable = visible - dependencies.values.toSet()
    }

    fun expanded(selected: Set<Int>): List<Int> {
        require(selected.isNotEmpty() && selectable.containsAll(selected)) { "Select one or more visible changes" }
        return (selected + selected.mapNotNull(dependencies::get)).sorted()
    }

    companion object {
        /** Rewrite only temporary references. Persistent IDs and the original transaction stay intact. */
        fun compact(tid: String, operations: List<ChangeOperation>, indices: List<Int>): List<ChangeOperation> {
            val remapped = mutableMapOf<String, EventRef>()
            fun resolve(ref: EventRef?): EventRef? =
                if (ref == null || ref.value.toLongOrNull() != null) ref else remapped.getValue(ref.value)
            return indices.mapIndexed { index, oldSeq ->
                when (val op = operations[oldSeq - 1]) {
                    is ChangeOperation.CreateEvent -> op.also { remapped["$tid:$oldSeq"] = EventRef("$tid:${index + 1}") }
                    is ChangeOperation.Attach -> op.copy(eventRef = resolve(op.eventRef))
                    is ChangeOperation.CreateItem -> op.copy(eventRef = resolve(op.eventRef))
                    else -> op
                }
            }
        }
    }
}
