package com.example.qqaihelper.ui

import android.content.res.Resources
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.core.view.isVisible
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.example.qqaihelper.R
import com.example.qqaihelper.data.Item

internal sealed interface TodayCard {
    data class Entry(val item: Item) : TodayCard
    data class Panel(val title: Int, val icon: Int, val body: String, val preview: String? = null) : TodayCard
}

internal fun TodayAgenda.summary(resources: Resources): String = when {
    today.isNotEmpty() -> resources.getString(R.string.today_open_items_summary, today.size)
    evening.tasks == 0 && evening.schedules == 0 -> resources.getString(R.string.today_nothing_due)
    tomorrow.isEmpty() -> resources.getString(R.string.today_all_finished)
    else -> resources.getString(R.string.today_tomorrow_summary, tomorrow.size)
}

internal fun TodayAgenda.cards(resources: Resources, reviewsAvailable: Boolean = true): List<TodayCard> = buildList {
    fun review(data: TodayReview, empty: Int, stats: Int, schedulesOnly: Int): String = when {
        !reviewsAvailable -> resources.getString(R.string.today_review_error)
        data.tasks > 0 -> resources.getString(stats, data.completed, data.tasks, data.schedules)
        data.schedules > 0 -> resources.getString(schedulesOnly, data.schedules)
        else -> resources.getString(empty)
    }

    today.forEach { add(TodayCard.Entry(it)) }
    val preview = if (today.isNotEmpty()) tomorrow.firstOrNull() else null
    add(TodayCard.Panel(
        R.string.today_tomorrow_preview, R.drawable.ic_calendar,
        if (tomorrow.isEmpty()) resources.getString(R.string.today_tomorrow_empty)
        else resources.getString(R.string.today_tomorrow_count, tomorrow.size),
        preview?.let { resources.getString(R.string.today_first_item, it.title) },
    ))
    if (today.isEmpty()) tomorrow.forEach { add(TodayCard.Entry(it)) }
    add(TodayCard.Panel(
        R.string.today_evening_review, R.drawable.ic_history,
        review(evening, R.string.today_review_empty, R.string.today_review_stats, R.string.today_review_schedules),
    ))
    add(TodayCard.Panel(
        R.string.today_weekly_review, R.drawable.ic_receipt,
        review(week, R.string.today_week_empty, R.string.today_week_stats, R.string.today_week_schedules),
    ))
    if (earlier.isNotEmpty()) {
        add(TodayCard.Panel(
            R.string.today_earlier_title, R.drawable.ic_history,
            resources.getString(R.string.today_earlier_count, earlier.size),
        ))
        earlier.forEach { add(TodayCard.Entry(it)) }
    }
}

/** One scroll surface keeps the reviews reachable even with large text on a short display. */
internal class TodayCards(
    private val onDone: (Long, Boolean) -> Unit,
    private val onOpen: (Long, Boolean) -> Unit,
) : ListAdapter<TodayCard, RecyclerView.ViewHolder>(Changes) {
    override fun getItemViewType(position: Int) = when (getItem(position)) {
        is TodayCard.Entry -> R.layout.item_today_entry
        is TodayCard.Panel -> R.layout.item_today_panel
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val view = LayoutInflater.from(parent.context).inflate(viewType, parent, false)
        return if (viewType == R.layout.item_today_entry) ScheduleItemAdapter.ItemViewHolder(view)
        else PanelHolder(view)
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        when (val card = getItem(position)) {
            is TodayCard.Entry -> (holder as ScheduleItemAdapter.ItemViewHolder).bind(card.item, onDone, onOpen)
            is TodayCard.Panel -> (holder as PanelHolder).bind(card)
        }
    }

    private class PanelHolder(view: View) : RecyclerView.ViewHolder(view) {
        val title: TextView = view.findViewById(R.id.todayPanelTitle)
        val body: TextView = view.findViewById(R.id.todayPanelBody)
        val preview: TextView = view.findViewById(R.id.todayPanelPreview)

        init {
            ViewCompat.setAccessibilityHeading(title, true)
        }

        fun bind(panel: TodayCard.Panel) {
            title.setText(panel.title)
            title.setCompoundDrawablesRelativeWithIntrinsicBounds(panel.icon, 0, 0, 0)
            body.text = panel.body
            preview.text = panel.preview
            preview.isVisible = panel.preview != null
        }
    }

    private object Changes : DiffUtil.ItemCallback<TodayCard>() {
        override fun areItemsTheSame(old: TodayCard, new: TodayCard) = when {
            old is TodayCard.Entry && new is TodayCard.Entry -> old.item.id == new.item.id
            old is TodayCard.Panel && new is TodayCard.Panel -> old.title == new.title
            else -> false
        }

        override fun areContentsTheSame(old: TodayCard, new: TodayCard) = old == new
    }
}
