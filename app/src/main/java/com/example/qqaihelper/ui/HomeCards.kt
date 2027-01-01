package com.example.qqaihelper.ui

import android.content.Context
import android.content.res.ColorStateList
import android.view.LayoutInflater
import android.view.ViewGroup
import android.widget.CheckBox
import android.widget.TextView
import androidx.core.view.isVisible
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.example.qqaihelper.R
import com.example.qqaihelper.data.Item
import com.example.qqaihelper.data.ItemType
import com.example.qqaihelper.data.ScheduleTime
import com.example.qqaihelper.data.allDayLabel
import com.example.qqaihelper.data.isOverdueTask
import com.google.android.material.card.MaterialCardView
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter

internal data class HomeCard(
    val item: Item,
    val group: String?,
    val reminders: List<String>,
    val startsAt: String?,
    val style: DeadlineStyle,
    val overdue: Boolean,
    val date: LocalDate,
    val zone: ZoneId,
)

internal fun ScheduleUiState.cardsFor(filterId: Long, priority: Boolean, now: Long): List<HomeCard> {
    val zone = ZoneId.systemDefault()
    val clock = Clock.fixed(Instant.ofEpochMilli(now), zone)
    val today = LocalDate.now(clock)
    val iso = ScheduleTime.iso(now)
    val groups = activeEvents.associateBy { it.id }
    return homeItems(filterId, priority).map { item ->
        val event = groups[item.eventId]
        val start = event?.takeIf {
            item.type == ItemType.SCHEDULE && item.nextOccurrence == null && it.endAt == item.dueAt
        }?.startAt
        HomeCard(
            item, event?.title?.takeIf { filterId <= 0 }, todayReminders[item.id].orEmpty(), start,
            DeadlineStyle.forItem(item, clock), item.isOverdueTask(iso), today, zone,
        )
    }
}

internal class HomeCards(
    private val onDone: (Long, Boolean) -> Unit,
    private val onOpen: (Long, Boolean) -> Unit,
) : ListAdapter<HomeCard, HomeCards.Holder>(Diff) {
    init {
        setHasStableIds(true)
        stateRestorationPolicy = StateRestorationPolicy.PREVENT_WHEN_EMPTY
    }

    override fun getItemId(position: Int) = getItem(position).item.id
    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
        val card = LayoutInflater.from(parent.context).inflate(R.layout.item_home_card, parent, false)
        return Holder(card as MaterialCardView)
    }

    override fun onBindViewHolder(holder: Holder, position: Int) = holder.bind(getItem(position))

    inner class Holder(private val card: MaterialCardView) : RecyclerView.ViewHolder(card) {
        private val title = card.findViewById<TextView>(R.id.scheduleItemTitle)
        private val note = card.findViewById<TextView>(R.id.scheduleItemNote)
        private val due = card.findViewById<TextView>(R.id.scheduleItemDue)
        private val late = card.findViewById<TextView>(R.id.homeLate)
        private val reminder = card.findViewById<TextView>(R.id.homeReminder)
        private val done = card.findViewById<CheckBox>(R.id.scheduleItemDone)
        private val inferred = card.findViewById<TextView>(R.id.scheduleItemInferred)
        private val group = card.findViewById<TextView>(R.id.homeCardGroup)

        fun bind(row: HomeCard) {
            val item = row.item
            val context = card.context
            val task = item.type == ItemType.TASK
            val ink = context.getColor(row.style.foreground)
            val secondary = context.getColor(row.style.supporting)
            card.setCardBackgroundColor(context.getColor(row.style.background))
            card.setOnClickListener { onOpen(item.id, false) }
            title.text = item.title
            title.setTextColor(ink)
            note.text = item.content?.trim()?.takeUnless { it == item.title }
            note.isVisible = note.text.isNotBlank()
            late.isVisible = row.overdue
            late.setTextColor(context.getColor(R.color.notify_overdue))
            late.backgroundTintList = ColorStateList.valueOf(context.getColor(R.color.white))
            for (label in listOf(due, done, note, reminder, inferred, group)) label.setTextColor(secondary)
            val tint = ColorStateList.valueOf(secondary)
            due.compoundDrawablesRelative.forEach { it?.mutate()?.setTintList(tint) }
            reminder.compoundDrawablesRelative.forEach { it?.mutate()?.setTintList(tint) }
            val date = row.dateLabel(context)
            due.isVisible = !task && date.isNotEmpty()
            due.text = if (task) null else date
            done.isVisible = task
            done.buttonTintList = tint
            done.text = when {
                !task -> null
                date.isBlank() -> context.getString(R.string.home_undated)
                else -> context.getString(R.string.home_deadline, date)
            }
            done.contentDescription = if (task) {
                context.getString(R.string.schedule_task_done_named, item.title) + " · " + done.text
            } else null
            done.setOnCheckedChangeListener(null)
            done.isChecked = item.done
            done.setOnCheckedChangeListener { _, checked -> onDone(item.id, checked) }
            val times = row.reminders.mapNotNull { it.asInstant() }
                .map { TIME.format(it.atZone(row.zone)) }.distinct()
            reminder.isVisible = times.isNotEmpty()
            reminder.text = if (times.size <= 1) context.getString(R.string.home_reminder, times.firstOrNull().orEmpty())
                else context.getString(R.string.home_multiple_reminders, times.joinToString(" · "))
            group.isVisible = row.group != null
            group.text = row.group
            inferred.isVisible = item.dueInferred
            inferred.setOnClickListener { onOpen(item.id, true) }
        }
    }

    private fun HomeCard.dateLabel(context: Context): String {
        item.allDayLabel(zone)?.let { return it }
        val timestamp = item.nextOccurrence ?: item.dueAt ?: return ""
        val due = timestamp.asInstant()?.atZone(zone) ?: return timestamp
        val locale = context.resources.configuration.locales[0]
        fun day(local: LocalDate): String = when (local) {
            date -> context.getString(R.string.home_today)
            date.plusDays(1) -> context.getString(R.string.home_tomorrow)
            date.minusDays(1) -> context.getString(R.string.home_yesterday)
            else -> {
                val fields = if (local.year == date.year) "MMMd" else "yMMMd"
                val pattern = android.text.format.DateFormat.getBestDateTimePattern(locale, fields)
                DateTimeFormatter.ofPattern(pattern, locale).format(local)
            }
        }
        val end = context.getString(R.string.home_clock, day(due.toLocalDate()), TIME.format(due))
        val start = startsAt?.asInstant()?.atZone(zone)?.takeIf { it.isBefore(due) } ?: return end
        val from = context.getString(R.string.home_clock, day(start.toLocalDate()), TIME.format(start))
        return from + "–" + if (start.toLocalDate() == due.toLocalDate()) TIME.format(due) else end
    }

    private fun String.asInstant() = runCatching { Instant.parse(this) }.getOrNull()

    private object Diff : DiffUtil.ItemCallback<HomeCard>() {
        override fun areItemsTheSame(oldItem: HomeCard, newItem: HomeCard) = oldItem.item.id == newItem.item.id
        override fun areContentsTheSame(oldItem: HomeCard, newItem: HomeCard) = oldItem == newItem
    }

    private companion object {
        val TIME: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm")
    }
}
