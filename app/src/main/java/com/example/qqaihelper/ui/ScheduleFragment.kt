package com.example.qqaihelper.ui

import android.os.Bundle
import android.content.Intent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.IntentFilter
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Toast
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.children
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.StaggeredGridLayoutManager
import androidx.recyclerview.widget.StaggeredGridLayoutManager.VERTICAL
import com.example.qqaihelper.data.Event
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.core.util.Pair
import androidx.fragment.app.Fragment
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.recyclerview.widget.RecyclerView
import com.example.qqaihelper.HomeActivity
import com.example.qqaihelper.DraftInboxActivity
import com.example.qqaihelper.R
import com.example.qqaihelper.data.AiUndoRepository
import com.example.qqaihelper.data.AppGraph
import com.example.qqaihelper.reminder.ReminderFallbackStore
import com.example.qqaihelper.reminder.ReminderScheduler
import com.google.android.material.button.MaterialButton
import com.google.android.material.datepicker.MaterialDatePicker
import com.google.android.material.snackbar.Snackbar
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset

/** Persist navigation choices separately from the event and item records. */
class ScheduleHomeState(private val state: SavedStateHandle) : ViewModel() {
    var filter: Long
        get() = state["filter"] ?: HOME_TODAY
        set(value) { state["filter"] = value }
    var priority: Boolean
        get() = state["priority"] ?: false
        set(value) { state["priority"] = value }
    var query: String
        get() = state["query:$filter"] ?: ""
        set(value) { state["query:$filter"] = value }
}

/** One timeline shared by Today, All and real event groups. */
class ScheduleFragment : Fragment() {
    private lateinit var viewModel: ScheduleViewModel
    private lateinit var home: ScheduleHomeState
    private var renderJob: Job? = null
    private var refreshJob: Job? = null
    private val timeChanges = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = viewModel.loadSchedule()
    }
    private lateinit var graph: AppGraph

    private val editItemLauncher = registerItemEditor({ graph }) { viewModel.loadSchedule() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        home = ViewModelProvider(requireActivity())[ScheduleHomeState::class.java]
        graph = HomeActivity.graphFor(requireContext().applicationContext)
        viewModel = ViewModelProvider(
            this,
            ScheduleViewModelFactory(graph)
        )[ScheduleViewModel::class.java]
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View = inflater.inflate(R.layout.fragment_schedule, container, false)

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        bindReminderRetry(view, graph)
        bindOrganizer(view) { viewModel.loadSchedule() }
        val adapter = HomeCards(viewModel::setDone) { id, confirm ->
            editItemLauncher.launch(ItemEditActivity.createIntent(requireContext(), id, confirm))
        }
        val list = view.findViewById<RecyclerView>(R.id.scheduleList)
        val mode = view.findViewById<MaterialButton>(R.id.homeViewMode)
        val config = resources.configuration
        val layout = StaggeredGridLayoutManager(
            ScheduleLargeFontLayout.columns(config.screenWidthDp, config.fontScale, home.priority), VERTICAL
        )
        list.layoutManager = layout
        list.adapter = adapter
        fun updateMode() {
            mode.setIconResource(if (home.priority) R.drawable.ic_home_card_grid else R.drawable.ic_home_priority)
            mode.contentDescription = getString(if (home.priority) R.string.home_grid else R.string.home_list)
            layout.spanCount = ScheduleLargeFontLayout.columns(config.screenWidthDp, config.fontScale, home.priority)
        }
        updateMode()
        ViewCompat.setAccessibilityHeading(view.findViewById(R.id.scheduleHeading), true)
        val search = view.findViewById<EditText>(R.id.scheduleSearch)
        val empty = view.findViewById<TextView>(R.id.scheduleEmpty)
        val emptyReview = view.findViewById<View>(R.id.homeEmptyReview)
        val all = view.findViewById<MaterialButton>(R.id.filterAll)
        val today = view.findViewById<MaterialButton>(R.id.filterToday)
        val groups = view.findViewById<LinearLayout>(R.id.homeGroupFilters)
        if (config.fontScale >= 1.5f) {
            for (filter in listOf(all, today)) filter.setPaddingRelative(6, filter.paddingTop, 6, filter.paddingBottom)
        }
        val fixedWidth = (config.screenWidthDp * resources.displayMetrics.density * 0.28f).toInt()
        all.maxWidth = fixedWidth
        today.maxWidth = fixedWidth
        var groupNames = emptyList<Pair<Long, String>>()
        var resetPosition = false
        fun selectedGroup() = viewModel.uiState.value?.activeEvents?.find { it.id == home.filter }
        fun markSelection() {
            all.isSelected = home.filter == HOME_ALL
            today.isSelected = home.filter == HOME_TODAY
            for (child in groups.children) child.isSelected = child.tag == home.filter
        }
        fun switchFilter(id: Long) {
            if (home.filter == id) return
            home.filter = id
            markSelection()
            resetPosition = true
            val query = home.query
            if (search.text.toString() != query) {
                search.setText(query)
                search.setSelection(query.length)
            }
            viewModel.loadSchedule()
        }
        fun populateGroups(events: List<Event>) {
            val names = events.map { Pair(it.id, it.title) }
            if (groups.childCount > 0 && names == groupNames) return
            groupNames = names
            groups.removeAllViews()
            for (event in events) {
                val button = layoutInflater.inflate(R.layout.home_event_filter, groups, false) as MaterialButton
                button.text = event.title
                button.tag = event.id
                button.tooltipText = event.title
                button.setOnClickListener { switchFilter(event.id) }
                button.setOnLongClickListener {
                    startActivity(EventEditActivity.newIntent(requireContext(), event.id))
                    true
                }
                groups.addView(button)
            }
            val create = layoutInflater.inflate(R.layout.home_event_filter, groups, false) as MaterialButton
            create.setIconResource(R.drawable.ic_add)
            create.iconPadding = 0
            create.iconGravity = MaterialButton.ICON_GRAVITY_TEXT_START
            create.contentDescription = getString(R.string.home_group)
            create.setOnClickListener { startActivity(EventEditActivity.newIntent(requireContext())) }
            groups.addView(create)
            markSelection()
        }
        markSelection()
        all.setOnClickListener { switchFilter(HOME_ALL) }
        today.setOnClickListener { switchFilter(HOME_TODAY) }
        mode.setOnClickListener {
            home.priority = !home.priority
            updateMode()
            resetPosition = true
            viewModel.loadSchedule()
        }
        search.setText(home.query)
        search.doAfterTextChanged {
            home.query = it.toString()
            resetPosition = true
            viewModel.search(home.query)
        }
        if (home.query != viewModel.uiState.value?.searchQuery) viewModel.search(home.query)
        search.setOnEditorActionListener { _, action, _ ->
            if (action != EditorInfo.IME_ACTION_SEARCH) return@setOnEditorActionListener false
            search.clearFocus()
            androidx.core.view.WindowCompat.getInsetsController(requireActivity().window, search)
                .hide(WindowInsetsCompat.Type.ime())
            true
        }

        fun showReviews() {
            if (childFragmentManager.findFragmentByTag("reviews") == null) {
                TodayFragment().show(childFragmentManager, "reviews")
            }
        }
        emptyReview.setOnClickListener { showReviews() }
        val guide = view.findViewById<View>(R.id.homeQuickStartCard)
        val guidePrefs = requireContext().getSharedPreferences("quick_start", Context.MODE_PRIVATE)
        val openGuide = view.findViewById<View>(R.id.homeQuickStart)
        if (config.screenHeightDp < 650 || config.fontScale > 1.3f) {
            view.findViewById<View>(R.id.homeQuickStartHint).isVisible = false
            val inset = resources.getDimensionPixelSize(R.dimen.notify_space_sm)
            openGuide.setPaddingRelative(openGuide.paddingStart, inset, openGuide.paddingEnd, inset)
        }
        openGuide.setOnClickListener { QuickStartSheet.show(childFragmentManager) }
        view.findViewById<View>(R.id.homeQuickStartDismiss).setOnClickListener {
            guidePrefs.edit().putBoolean("dismissed", true).apply()
            guide.isVisible = false
            val message = getString(R.string.guide_hidden, getString(R.string.tab_settings), getString(R.string.guide_title))
            Toast.makeText(requireContext(), message, Toast.LENGTH_SHORT).show()
        }
        childFragmentManager.setFragmentResultListener("reviews_closed", viewLifecycleOwner) { _, _ ->
            viewModel.loadSchedule()
        }
        view.findViewById<View>(R.id.scheduleCreateEvent).setOnClickListener {
            val event = selectedGroup()
            QuickItemSheet.show(childFragmentManager, event?.id, event?.title)
        }
        childFragmentManager.setFragmentResultListener(QuickItemSheet.SAVED, viewLifecycleOwner) { _, _ ->
            viewModel.loadSchedule()
        }
        view.findViewById<View>(R.id.homeMore).setOnClickListener {
            if (childFragmentManager.findFragmentByTag(ScheduleActionsSheet.REQUEST) != null) return@setOnClickListener
            val audit = viewModel.uiState.value?.todayAudit ?: TodayAudit()
            val text = getString(R.string.schedule_today_audit, audit.createdCount, audit.ignoredCount, audit.updatedCount)
            ScheduleActionsSheet.create(selectedGroup()?.title, text).show(childFragmentManager, ScheduleActionsSheet.REQUEST)
        }
        childFragmentManager.setFragmentResultListener(ScheduleActionsSheet.REQUEST, viewLifecycleOwner) { _, result ->
            when (result.getInt(ScheduleActionsSheet.ACTION)) {
                R.id.scheduleNewGroup -> startActivity(EventEditActivity.newIntent(requireContext()))
                R.id.scheduleEditGroup -> selectedGroup()?.let {
                    startActivity(EventEditActivity.newIntent(requireContext(), it.id))
                }
                R.id.scheduleFullEdit -> editItemLauncher.launch(
                    ItemEditActivity.createIntent(requireContext(), 0L, eventId = selectedGroup()?.id)
                )
                R.id.scheduleReview -> showReviews()
                R.id.scheduleArchives -> showArchives()
                R.id.scheduleHistory -> {
                    switchFilter(HOME_ALL)
                    search.setText("")
                    viewModel.filterDates(null, graph.clock.now())
                }
                R.id.scheduleDrafts -> startActivity(Intent(requireContext(), DraftInboxActivity::class.java))
                R.id.scheduleSubtasks -> startActivity(Intent(requireContext(), SubtaskActivity::class.java))
                R.id.scheduleOrganize -> OrganizeDialogFragment.show(childFragmentManager)
                R.id.scheduleUndoAi -> viewModel.undoLatestAiBatch()
            }
        }
        val clearDates = view.findViewById<MaterialButton>(R.id.scheduleSearchClearDates)
        clearDates.setOnClickListener { viewModel.filterDates(null, null) }
        @Suppress("UNCHECKED_CAST")
        val restoredPicker = childFragmentManager.findFragmentByTag(DATE_PICKER_TAG)
            as? MaterialDatePicker<Pair<Long, Long>>
        restoredPicker?.let(::bindDatePicker)
        view.findViewById<MaterialButton>(R.id.scheduleSearchDates).setOnClickListener {
            if (childFragmentManager.findFragmentByTag(DATE_PICKER_TAG) == null) {
                val picker = MaterialDatePicker.Builder.dateRangePicker()
                    .setTitleText(R.string.schedule_search_dates)
                    .build()
                bindDatePicker(picker)
                picker.showNow(childFragmentManager, DATE_PICKER_TAG)
            }
        }
        viewModel.uiState.observe(viewLifecycleOwner) { state ->
            renderJob?.cancel()
            refreshJob?.cancel()
            clearDates.isVisible = state.hasDateFilter
            if (state.loaded) {
                populateGroups(state.activeEvents)
                if (home.filter > 0 && selectedGroup() == null) {
                    switchFilter(HOME_ALL)
                    return@observe
                }
            }
            val filter = home.filter
            val priority = home.priority
            val now = graph.clock.now()
            val date = Instant.ofEpochMilli(now).atZone(ZoneId.systemDefault())
            val pattern = android.text.format.DateFormat.getBestDateTimePattern(config.locales[0], "MMMEd")
            view.findViewById<TextView>(R.id.homeDate).text =
                java.time.format.DateTimeFormatter.ofPattern(pattern, config.locales[0]).format(date)
            renderJob = viewLifecycleOwner.lifecycleScope.launch {
                val rows = withContext(Dispatchers.Default) { state.cardsFor(filter, priority, now) }
                if (filter != home.filter || priority != home.priority || state.searchQuery != home.query) return@launch
                adapter.submitList(rows) {
                    if (resetPosition) {
                        list.scrollToPosition(0)
                        resetPosition = false
                    }
                }
                val unfilteredToday = filter == HOME_TODAY && state.searchResults == null
                empty.setText(when {
                    state.loadFailed -> R.string.schedule_load_retry
                    !state.loaded -> R.string.schedule_loading
                    state.searchResults != null -> R.string.schedule_search_empty
                    unfilteredToday -> R.string.home_today_empty
                    filter > 0 -> R.string.home_group_empty
                    else -> R.string.schedule_empty
                })
                empty.setOnClickListener(if (state.loadFailed) View.OnClickListener { viewModel.loadSchedule() } else null)
                empty.isClickable = state.loadFailed
                empty.isFocusable = state.loadFailed
                emptyReview.isVisible = state.loaded && unfilteredToday
                guide.isVisible = state.loaded && !state.loadFailed && unfilteredToday &&
                    state.timeline.isEmpty() && !guidePrefs.getBoolean("dismissed", false)
                view.findViewById<View>(R.id.homeEmptyContainer).isVisible = rows.isEmpty()
            }
            if (state.loaded) {
                val midnight = date.toLocalDate().plusDays(1).atStartOfDay(date.zone).toInstant().toEpochMilli()
                refreshJob = viewLifecycleOwner.lifecycleScope.launch {
                    val next = withContext(Dispatchers.Default) {
                        state.timeline.asSequence().mapNotNull { it.nextOccurrence ?: it.dueAt }
                            .mapNotNull { runCatching { Instant.parse(it).toEpochMilli() + 1L }.getOrNull() }
                            .filter { it > now }.minOrNull() ?: midnight
                    }
                    delay((minOf(next, midnight) - graph.clock.now()).coerceAtLeast(1))
                    if (isResumed) viewModel.loadSchedule()
                }
            }
        }
        viewModel.undoEvent.observe(viewLifecycleOwner) { event ->
            if (event != null) {
                Snackbar.make(
                    view,
                    getString(
                        if (event.undoneCount > 0) {
                            R.string.schedule_undo_ai_done
                        } else {
                            R.string.schedule_undo_ai_none
                        },
                        event.undoneCount
                    ),
                    Snackbar.LENGTH_SHORT
                ).show()
                viewModel.consumeUndoEvent()
            }
        }
    }

    override fun onStart() {
        super.onStart()
        val changes = IntentFilter().apply {
            addAction(Intent.ACTION_DATE_CHANGED)
            addAction(Intent.ACTION_TIME_CHANGED)
            addAction(Intent.ACTION_TIMEZONE_CHANGED)
        }
        // All three are system-only broadcasts. The compat fallback before API 33
        // would instead require a private application permission from the sender.
        if (android.os.Build.VERSION.SDK_INT >= 33) {
            requireContext().registerReceiver(timeChanges, changes, Context.RECEIVER_NOT_EXPORTED)
        } else {
            requireContext().registerReceiver(timeChanges, changes)
        }
    }

    override fun onStop() {
        requireContext().unregisterReceiver(timeChanges)
        super.onStop()
    }

    private fun showArchives() {
        viewLifecycleOwner.lifecycleScope.launch {
            val archived = withContext(Dispatchers.IO) {
                graph.events.listWithSummary().filter { it.status == "archived" }
            }
            if (archived.isEmpty()) {
                Snackbar.make(requireView(), R.string.home_no_archives, Snackbar.LENGTH_SHORT).show()
                return@launch
            }
            val context = requireContext()
            val lifecycle = viewLifecycleOwner.lifecycle
            val dialog = com.google.android.material.dialog.MaterialAlertDialogBuilder(context)
                .setTitle(R.string.home_archives)
                .setItems(archived.map { it.title }.toTypedArray()) { _, index ->
                    startActivity(EventEditActivity.newIntent(context, archived[index].id))
                }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
            val observer = object : androidx.lifecycle.DefaultLifecycleObserver {
                override fun onDestroy(owner: androidx.lifecycle.LifecycleOwner) { dialog.dismiss() }
            }
            lifecycle.addObserver(observer)
            dialog.setOnDismissListener { lifecycle.removeObserver(observer) }
        }
    }

    private fun bindDatePicker(picker: MaterialDatePicker<Pair<Long, Long>>) {
        picker.clearOnPositiveButtonClickListeners()
        picker.addOnPositiveButtonClickListener { range ->
            val zone = ZoneId.systemDefault()
            val first = Instant.ofEpochMilli(range.first).atOffset(ZoneOffset.UTC).toLocalDate()
            val last = Instant.ofEpochMilli(range.second).atOffset(ZoneOffset.UTC).toLocalDate()
            viewModel.filterDates(
                first.atStartOfDay(zone).toInstant().toEpochMilli(),
                last.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
            )
        }
    }

    private companion object {
        const val DATE_PICKER_TAG = "scheduleDateRange"
    }

    override fun onResume() {
        super.onResume()
        viewModel.loadSchedule()
        view?.findViewById<android.widget.TextView>(R.id.reminderFallbackWarning)?.visibility =
            if (ReminderFallbackStore(requireContext()).hasInexactReminder()) View.VISIBLE else View.GONE
    }
}

private class ScheduleViewModelFactory(
    private val graph: AppGraph
) : ViewModelProvider.Factory {
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
        require(modelClass.isAssignableFrom(ScheduleViewModel::class.java))
        @Suppress("UNCHECKED_CAST")
        // C1 修复：撤销入口需要 AiUndoRepository；与组合根共用 helper 单连接。
        return ScheduleViewModel(
            graph,
            AiUndoRepository(graph.appContextValue, graph.helper, graph.clock),
            ReminderScheduler(graph.appContextValue)
        ) as T
    }
}
