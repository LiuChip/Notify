package com.example.qqaihelper.ui

import android.content.res.ColorStateList
import android.graphics.drawable.GradientDrawable
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.CheckBox
import android.widget.TextView
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.example.qqaihelper.R
import com.example.qqaihelper.data.Item
import com.example.qqaihelper.data.ItemType
import com.example.qqaihelper.data.allDayLabel
import com.google.android.material.card.MaterialCardView
import com.google.android.material.chip.Chip
import java.text.DateFormat
import java.time.Instant
import java.util.Date

class ScheduleAdapter(
    private val onDoneChanged: (id: Long, done: Boolean) -> Unit,
    private val onItemSelected: ((Long, Boolean) -> Unit)? = null,
    private val onEventSelected: ((Long) -> Unit)? = null
) : ListAdapter<EventGroup, ScheduleAdapter.EventViewHolder>(EventDiff) {

    init {
        setHasStableIds(true)
    }

    override fun getItemId(position: Int): Long = getItem(position).stableId

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): EventViewHolder {
        val view = LayoutInflater.from(parent.context).inflate(R.layout.item_event, parent, false)
        return EventViewHolder(view, onDoneChanged, onItemSelected, onEventSelected)
    }

    override fun onBindViewHolder(holder: EventViewHolder, position: Int) {
        holder.bind(getItem(position))
    }

    class EventViewHolder(
        view: View,
        onDoneChanged: (id: Long, done: Boolean) -> Unit,
        onItemSelected: ((Long, Boolean) -> Unit)?,
        private val onEventSelected: ((Long) -> Unit)?
    ) : RecyclerView.ViewHolder(view) {
        private val title: TextView = view.findViewById(R.id.eventTitle)
        private val status: Chip = view.findViewById(R.id.eventStatus)
        private val summary: TextView = view.findViewById(R.id.eventSummary)
        private val itemsAdapter = ScheduleItemAdapter(onDoneChanged, onItemSelected)

        init {
            view.findViewById<RecyclerView>(R.id.eventItems).apply {
                layoutManager = LinearLayoutManager(view.context)
                adapter = itemsAdapter
                isNestedScrollingEnabled = false
            }
        }

        fun bind(group: EventGroup) {
            val event = group.event
            val label = event?.title ?: itemView.context.getString(R.string.schedule_uncategorized)
            title.text = if (group.overdue) itemView.context.getString(R.string.schedule_overdue_group, label) else label
            val openEvent = onEventSelected
            title.setOnClickListener(if (event != null && openEvent != null) View.OnClickListener {
                openEvent(event.id)
            } else null)
            title.isClickable = event != null && openEvent != null
            status.visibility = if (event == null) View.GONE else View.VISIBLE
            status.text = when (event?.status) {
                "active" -> itemView.context.getString(R.string.schedule_event_active)
                "archived" -> itemView.context.getString(R.string.schedule_event_archived)
                else -> event?.status.orEmpty()
            }
            summary.text = itemView.context.getString(
                R.string.schedule_event_summary,
                group.scheduleCount,
                group.taskCount,
                group.taskDoneCount
            )
            itemsAdapter.submitList(group.items)
        }
    }

    private object EventDiff : DiffUtil.ItemCallback<EventGroup>() {
        override fun areItemsTheSame(oldItem: EventGroup, newItem: EventGroup): Boolean =
            oldItem.stableId == newItem.stableId

        override fun areContentsTheSame(oldItem: EventGroup, newItem: EventGroup): Boolean =
            oldItem == newItem
    }
}

// SQLite event IDs are positive. Keep 0 for ungrouped rows and reserve the sign bit
// for the overdue section so the same event can appear in both sections.
internal val EventGroup.stableId: Long
    get() = (event?.id ?: 0L) or (if (overdue) Long.MIN_VALUE else 0L)

internal class ScheduleItemAdapter(
    private val onDoneChanged: (id: Long, done: Boolean) -> Unit,
    private val onItemSelected: ((Long, Boolean) -> Unit)? = null
) : ListAdapter<Item, ScheduleItemAdapter.ItemViewHolder>(ItemDiff) {

    init {
        setHasStableIds(true)
    }

    override fun getItemId(position: Int): Long = getItem(position).id

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ItemViewHolder {
        val view = LayoutInflater.from(parent.context).inflate(R.layout.item_schedule, parent, false)
        return ItemViewHolder(view)
    }

    override fun onBindViewHolder(holder: ItemViewHolder, position: Int) {
        holder.bind(getItem(position), onDoneChanged, onItemSelected)
    }

    class ItemViewHolder(view: View) : RecyclerView.ViewHolder(view) {
        private val title: TextView = view.findViewById(R.id.scheduleItemTitle)
        private val note: TextView = view.findViewById(R.id.scheduleItemNote)
        private val due: TextView = view.findViewById(R.id.scheduleItemDue)
        private val dueRaw: TextView = view.findViewById(R.id.scheduleItemDueRaw)
        private val type: TextView = view.findViewById(R.id.scheduleItemType)
        private val done: CheckBox = view.findViewById(R.id.scheduleItemDone)
        private val inferred: Chip = view.findViewById(R.id.scheduleItemInferred)

        private val rowSurface = if (view is MaterialCardView) null else GradientDrawable().apply {
            cornerRadius = view.resources.getDimension(R.dimen.notify_card_corner_radius)
            view.background = this
            val inset = view.resources.getDimensionPixelSize(R.dimen.notify_space_md)
            val vertical = view.resources.getDimensionPixelSize(R.dimen.notify_space_sm)
            view.setPaddingRelative(inset, vertical, inset, vertical)
        }

        private fun applyStyle(style: DeadlineStyle) {
            val context = itemView.context
            val background = context.getColor(style.background)
            val card = itemView as? MaterialCardView
            if (card != null) card.setCardBackgroundColor(background)
            else rowSurface?.setColor(background)
            val ink = context.getColor(style.foreground)
            val supporting = context.getColor(style.supporting)
            title.setTextColor(ink)
            due.setTextColor(supporting)
            dueRaw.setTextColor(supporting)
            note.setTextColor(supporting)
            type.setTextColor(supporting)
            done.buttonTintList = ColorStateList.valueOf(supporting)
        }

        fun bind(item: Item, onDoneChanged: (id: Long, done: Boolean) -> Unit, onItemSelected: ((Long, Boolean) -> Unit)?) {
            itemView.setOnClickListener(onItemSelected?.let { openItem ->
                View.OnClickListener { openItem(item.id, false) }
            })
            itemView.isClickable = onItemSelected != null
            inferred.setOnClickListener(onItemSelected?.let { openItem ->
                View.OnClickListener { openItem(item.id, true) }
            })
            inferred.isClickable = onItemSelected != null
            inferred.isFocusable = onItemSelected != null
            val style = DeadlineStyle.forItem(item)
            applyStyle(style)
            title.text = item.title
            note.text = item.content?.trim()?.takeIf { it.isNotBlank() && it != item.title }
            note.visibility = if (note.text.isEmpty()) View.GONE else View.VISIBLE
            done.contentDescription = done.context.getString(R.string.schedule_task_done_named, item.title)
            due.text = item.allDayLabel() ?: (item.nextOccurrence ?: item.dueAt)?.let { text ->
                runCatching {
                    DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT)
                        .format(Date.from(Instant.parse(text)))
                }.getOrDefault(text)
            }.orEmpty()
            due.visibility = if (due.text.isEmpty()) View.GONE else View.VISIBLE
            type.setText(
                when (item.type) {
                    ItemType.SCHEDULE -> R.string.schedule_type_schedule
                    ItemType.TASK -> when (style) {
                        DeadlineStyle.OVERDUE -> R.string.task_deadline_overdue
                        DeadlineStyle.TODAY -> R.string.task_deadline_today
                        DeadlineStyle.TOMORROW -> R.string.task_deadline_tomorrow
                        else -> R.string.schedule_type_task
                    }
                    ItemType.MEMO -> R.string.schedule_type_memo
                }
            )
            done.setOnCheckedChangeListener(null)
            done.visibility = if (item.type == ItemType.TASK) View.VISIBLE else View.GONE
            done.isChecked = item.done
            done.setOnCheckedChangeListener { _, checked -> onDoneChanged(item.id, checked) }
            inferred.visibility = if (item.dueInferred) View.VISIBLE else View.GONE
            val original = item.dueRaw?.takeIf { item.dueInferred && it.isNotBlank() }
            dueRaw.text = original?.let { dueRaw.context.getString(R.string.item_edit_due_source, it) }.orEmpty()
            dueRaw.visibility = if (original == null) View.GONE else View.VISIBLE
        }
    }

    private object ItemDiff : DiffUtil.ItemCallback<Item>() {
        override fun areItemsTheSame(oldItem: Item, newItem: Item): Boolean = oldItem.id == newItem.id
        override fun areContentsTheSame(oldItem: Item, newItem: Item): Boolean = oldItem == newItem
    }
}
