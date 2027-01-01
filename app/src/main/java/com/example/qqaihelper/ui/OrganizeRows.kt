package com.example.qqaihelper.ui

import android.content.Context
import android.view.View
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.AccessibilityDelegateCompat
import androidx.core.view.ViewCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import androidx.core.view.isVisible
import com.example.qqaihelper.R
import com.example.qqaihelper.agent.ChangeOperation
import com.example.qqaihelper.agent.EventRef
import org.json.JSONObject
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

/** Use only the published snapshot. A later edit marks a conflict without changing what was proposed. */
internal class OrganizeRows(private val root: LinearLayout, private val select: (Int) -> Unit) {
    private val context = root.context
    private var displayed: OrganizeController.Review? = null
    private val views = linkedMapOf<Int, View>()

    fun render(state: OrganizeViewModel.State) {
        val review = state.review
        if (displayed !== review) {
            displayed = review
            views.clear()
            root.removeAllViews()
            if (review != null) {
                val text = ReviewLabels(context, review)
                for (index in review.indices.sorted()) {
                    val view = android.view.LayoutInflater.from(context).inflate(R.layout.row_organize, root, false)
                    val (title, detail) = text.describe(review.operations[index - 1])
                    view.findViewById<TextView>(R.id.organizeRowTitle).text = title
                    view.findViewById<TextView>(R.id.organizeRowDetail).text = detail
                    view.setOnClickListener { select(index) }
                    ViewCompat.setAccessibilityDelegate(view, object : AccessibilityDelegateCompat() {
                        override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfoCompat) {
                            super.onInitializeAccessibilityNodeInfo(host, info)
                            info.className = CheckBox::class.java.name
                            info.isCheckable = true
                            info.isChecked = host.findViewById<CheckBox>(R.id.organizeCheck).isChecked
                        }
                    })
                    views[index] = view
                    root.addView(view)
                }
            }
        }
        for ((index, view) in views) {
            val selected = index in state.selected
            val conflicting = index in state.conflicts
            view.isEnabled = !conflicting || selected
            view.findViewById<CheckBox>(R.id.organizeCheck).apply {
                isEnabled = view.isEnabled
                isChecked = selected
            }
            view.findViewById<TextView>(R.id.organizeConflict).apply {
                isVisible = conflicting
                if (conflicting) setText(if (index in state.deleted) R.string.organize_deleted else R.string.organize_changed)
            }
        }
    }
}

private class ReviewLabels(private val context: Context, review: OrganizeController.Review) {
    private val snapshot = review.snapshot.snapshot.rowPreconditions
    private val names = review.operations.mapIndexedNotNull { position, op ->
        (op as? ChangeOperation.CreateEvent)?.let { "${review.id}:${position + 1}" to it.title }
    }.toMap()

    private fun row(table: String, id: Long) = snapshot["$table:$id"]?.takeUnless { it == "<missing>" }?.let(::JSONObject)
    private val duplicates = snapshot.mapNotNull { (key, value) ->
        val kind = key.substringBefore(':')
        if (kind !in setOf("item", "event") || value == "<missing>") null
        else kind to JSONObject(value).optString("title")
    }.groupingBy { it }.eachCount()

    private fun name(table: String, id: Long): String {
        val record = row(table, id) ?: return "#$id"
        val title = record.optString("title")
        if (duplicates[table to title] == 1) return title
        val time = record.optString("due_at").takeIf { !record.isNull("due_at") && it.isNotBlank() }
        return listOfNotNull(title, time?.let(::due), "#$id").joinToString(" · ")
    }
    private fun group(id: Long?) = id?.let { name("event", it) } ?: context.getString(R.string.organize_ungrouped)
    private fun destination(ref: EventRef?): String = names[ref?.value]?.let {
        context.getString(R.string.organize_new_group, it)
    } ?: group(ref?.value?.toLongOrNull())
    private fun due(stamp: String) = runCatching {
        DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT)
            .withLocale(context.resources.configuration.locales[0]).withZone(ZoneId.systemDefault()).format(Instant.parse(stamp))
    }.getOrDefault(stamp)

    fun describe(op: ChangeOperation): Pair<String, String> = with(context) {
        when (op) {
            is ChangeOperation.Attach -> {
                val item = row("item", op.itemId)
                val source = item?.takeUnless { it.isNull("event_id") }?.getLong("event_id")
                name("item", op.itemId) to getString(R.string.organize_moved, group(source), destination(op.eventRef))
            }
            is ChangeOperation.CreateItem -> op.title to getString(R.string.organize_create_item, due(op.due), destination(op.eventRef))
            is ChangeOperation.CreateEvent -> op.title to getString(R.string.organize_create_group)
            is ChangeOperation.SoftDelete -> name("item", op.itemId) to getString(R.string.organize_delete_item)
            is ChangeOperation.RenameEvent -> name("event", op.eventId) to getString(R.string.organize_rename, op.title)
            is ChangeOperation.MergeItem -> op.title to getString(R.string.organize_join_items,
                op.sourceIds.joinToString { name("item", it) } + " · " + due(op.due))
            is ChangeOperation.MergeEvent -> op.title to getString(R.string.organize_join_events,
                op.sourceIds.joinToString { name("event", it) })
            is ChangeOperation.SplitEvent -> name("event", op.eventId) to getString(R.string.organize_split_group,
                op.sourceGroups())
        }
    }

    private fun ChangeOperation.SplitEvent.sourceGroups(): String =
        snapshot.keys.filter { it.startsWith("event:") && it != "event:$eventId" }
            .mapNotNull { it.substringAfter(':').toLongOrNull() }.joinToString { name("event", it) }
}
