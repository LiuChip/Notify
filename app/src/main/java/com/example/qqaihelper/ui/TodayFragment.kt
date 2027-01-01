package com.example.qqaihelper.ui

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.core.view.isVisible
import android.content.DialogInterface
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.bottomsheet.BottomSheetDialogFragment
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.example.qqaihelper.HomeActivity
import com.example.qqaihelper.R
import com.example.qqaihelper.data.ItemType
import com.example.qqaihelper.reminder.ReminderScheduler
import java.time.Instant
import java.time.ZoneId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Tomorrow and reviews are kept outside the Today filter so their entries never mix. */
class TodayFragment : BottomSheetDialogFragment() {
    override fun onStart() {
        super.onStart()
        (dialog as? BottomSheetDialog)?.behavior?.state = BottomSheetBehavior.STATE_EXPANDED
    }

    override fun onDismiss(dialog: DialogInterface) {
        if (isAdded) parentFragmentManager.setFragmentResult("reviews_closed", Bundle.EMPTY)
        super.onDismiss(dialog)
    }

    private val graph by lazy { HomeActivity.graphFor(requireContext().applicationContext) }
    private val viewModel: ScheduleViewModel by lazy {
        ViewModelProvider(this, object : ViewModelProvider.Factory {
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                @Suppress("UNCHECKED_CAST")
                return ScheduleViewModel(graph, scheduler = ReminderScheduler(graph.appContextValue)) as T
            }
        })[ScheduleViewModel::class.java]
    }
    private val editItemLauncher = registerItemEditor({ graph }) { viewModel.loadSchedule() }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View =
        inflater.inflate(R.layout.fragment_today, container, false)

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        view.findViewById<TextView>(R.id.todayTitle).setText(R.string.home_review)
        val header = TodayHeader(view) { viewModel.loadSchedule() }
        val adapter = TodayCards(viewModel::setDone) { id, confirmInferred ->
            editItemLauncher.launch(ItemEditActivity.createIntent(requireContext(), id, confirmInferred))
        }
        view.findViewById<RecyclerView>(R.id.todayList).apply {
            layoutManager = LinearLayoutManager(requireContext())
            this.adapter = adapter
        }
        var refresh: Job? = null
        viewModel.uiState.observe(viewLifecycleOwner) { state ->
            refresh?.cancel()
            if (state.loadFailed || !state.loaded) {
                header.showLoading(state.loadFailed)
                if (state.loadFailed) adapter.submitList(emptyList())
                return@observe
            }
            refresh = viewLifecycleOwner.lifecycleScope.launch {
                val zone = ZoneId.systemDefault()
                val now = graph.clock.now()
                val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
                val start = today.minusDays(6).atStartOfDay(zone).toInstant().toEpochMilli()
                val end = today.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
                val (agenda, available) = withContext(Dispatchers.IO) {
                    // The effective set excludes completed rows. A failed review query must not
                    // hide open items or present empty statistics as a successful review.
                    val history = try {
                        graph.items.search("", start, end)
                    } catch (_: android.database.SQLException) {
                        null
                    }
                    todayAgenda(state.events, history.orEmpty(), now, zone) to (history != null)
                }
                header.showAgenda(agenda, available)
                // Keep the review counts, but only tomorrow's entries belong in this panel.
                adapter.submitList(agenda.copy(today = emptyList(), earlier = emptyList()).cards(resources, available))
                view.findViewById<TextView>(R.id.todaySummary).isVisible = !available
                // Refresh at the next schedule end or local midnight. Overdue tasks stay visible.
                val nextEnd = agenda.today.asSequence().filter { it.type == ItemType.SCHEDULE }
                    .mapNotNull { it.nextOccurrence ?: it.dueAt }
                    .map { Instant.parse(it).toEpochMilli() + 1L }
                    .minOrNull() ?: end
                delay((minOf(end, nextEnd) - graph.clock.now()).coerceAtLeast(1L))
                if (isResumed) viewModel.loadSchedule()
            }
        }
    }

    override fun onResume() {
        super.onResume()
        viewModel.loadSchedule()
    }
}

internal class TodayHeader(view: View, onRetry: () -> Unit) {
    private val summary = view.findViewById<TextView>(R.id.todaySummary)
    private val retry = view.findViewById<View>(R.id.todayRetry)

    init {
        ViewCompat.setAccessibilityHeading(view.findViewById(R.id.todayTitle), true)
        retry.setOnClickListener {
            showLoading(failed = false)
            onRetry()
        }
    }

    fun showLoading(failed: Boolean) {
        summary.setText(if (failed) R.string.today_load_failed else R.string.today_loading)
        retry.isVisible = failed
    }

    fun showAgenda(agenda: TodayAgenda, reviewsAvailable: Boolean) {
        summary.text = agenda.summary(summary.resources)
        retry.isVisible = !reviewsAvailable
    }
}
