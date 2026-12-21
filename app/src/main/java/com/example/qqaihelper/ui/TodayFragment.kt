package com.example.qqaihelper.ui

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.fragment.app.Fragment
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.example.qqaihelper.HomeActivity
import com.example.qqaihelper.R
import com.example.qqaihelper.data.ItemType
import java.time.Instant
import java.time.ZoneId
import kotlinx.coroutines.launch

/** Focused Today surface. It switches to tomorrow only when no open item is due today. */
class TodayFragment : Fragment() {
    private val viewModel: ScheduleViewModel by lazy {
        ViewModelProvider(this, object : ViewModelProvider.Factory {
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                @Suppress("UNCHECKED_CAST")
                return ScheduleViewModel(HomeActivity.graphFor(requireContext())) as T
            }
        })[ScheduleViewModel::class.java]
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View =
        inflater.inflate(R.layout.fragment_today, container, false)

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val adapter = ScheduleAdapter({ id, done -> viewModel.setDone(id, done) })
        view.findViewById<RecyclerView>(R.id.todayList).apply {
            layoutManager = LinearLayoutManager(requireContext())
            this.adapter = adapter
        }
        viewModel.uiState.observe(viewLifecycleOwner) { state ->
            val zone = ZoneId.systemDefault()
            val today = Instant.ofEpochMilli(System.currentTimeMillis()).atZone(zone).toLocalDate()
            val open = state.events.flatMap { group -> group.items.filter { !it.done }.map { group to it } }
            val selectedDate = if (open.any { it.second.dueAt?.let { due -> Instant.parse(due).atZone(zone).toLocalDate() == today } == true }) today else today.plusDays(1)
            val selected = open.filter { (_, item) -> item.dueAt?.let { due -> Instant.parse(due).atZone(zone).toLocalDate() == selectedDate } == true }
                .groupBy({ it.first.event }, { it.second })
                .map { (event, items) -> EventGroup(event, items, items.count { it.type == ItemType.SCHEDULE }, items.count { it.type == ItemType.TASK }, 0) }
            adapter.submitList(selected)
            val itemCount = selected.sumOf { it.items.size }
            view.findViewById<TextView>(R.id.todaySummary).text = getString(
                if (selectedDate == today) R.string.today_open_items_summary else R.string.today_tomorrow_summary,
                itemCount,
            )
        }
        viewModel.loadSchedule()
    }
}
