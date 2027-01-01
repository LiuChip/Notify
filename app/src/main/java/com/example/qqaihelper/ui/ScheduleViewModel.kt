package com.example.qqaihelper.ui

import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.qqaihelper.data.AiUndoRepository
import com.example.qqaihelper.data.AppGraph
import com.example.qqaihelper.data.Event
import com.example.qqaihelper.data.Item
import com.example.qqaihelper.data.ItemType
import com.example.qqaihelper.data.ScheduleTime
import com.example.qqaihelper.data.isOverdueTask
import com.example.qqaihelper.reminder.ReminderScheduler
import com.example.qqaihelper.reminder.ReminderStore
import java.time.Instant
import java.time.ZoneId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class ScheduleUiState(
    val events: List<EventGroup> = emptyList(),
    val todayAudit: TodayAudit = TodayAudit(),
    val isEmpty: Boolean = true,
    val searchQuery: String = "",
    val searchResults: List<Item>? = null,
    val hasDateFilter: Boolean = false,
    internal val loadFailed: Boolean = false,
    internal val loaded: Boolean = false,
    val activeEvents: List<Event> = emptyList(),
    val todayReminders: Map<Long, List<String>> = emptyMap(),
    internal val timeline: List<Item> = emptyList(),
    internal val byPriority: List<Item> = emptyList(),
    internal val todayIds: Set<Long> = emptySet(),
)

data class EventGroup(
    val event: Event?,
    val items: List<Item>,
    val scheduleCount: Int,
    val taskCount: Int,
    val taskDoneCount: Int,
    val overdue: Boolean = false
)

data class TodayAudit(
    val createdCount: Int = 0,
    val ignoredCount: Int = 0,
    val updatedCount: Int = 0
)

/** 一次性撤销结果事件（null 用于清空消费后的事件）。 */
data class UndoEvent(val undoneCount: Int)

class ScheduleViewModel(
    private val graph: AppGraph,
    private val undoRepository: AiUndoRepository? = null,
    private val scheduler: ReminderScheduler? = null
) : ViewModel() {
    private val _uiState = MutableLiveData(ScheduleUiState())
    val uiState: LiveData<ScheduleUiState> = _uiState
    private val _undoEvent = MutableLiveData<UndoEvent?>()
    val undoEvent: LiveData<UndoEvent?> = _undoEvent

    private var readJob: Job? = null
    private var query = ""
    private var from: Long? = null
    private var until: Long? = null

    fun loadSchedule() = reload(debounce = false)

    fun search(text: String) {
        query = text
        reload(debounce = true)
    }

    fun filterDates(start: Long?, endExclusive: Long?) {
        from = start
        until = endExclusive
        reload(debounce = false)
    }

    private fun reload(debounce: Boolean) {
        readJob?.cancel()
        val text = query
        val start = from
        val end = until
        readJob = viewModelScope.launch {
            if (debounce) delay(300)
            if (_uiState.value?.loadFailed == true) {
                _uiState.value = ScheduleUiState(searchQuery = text, hasDateFilter = start != null || end != null)
            }
            _uiState.value = try {
                withContext(Dispatchers.IO) {
                    val now = graph.clock.now()
                    val searching = text.isNotBlank() || start != null || end != null
                    val results = if (searching) graph.items.search(text, start, end) else null
                    val zone = ZoneId.systemDefault()
                    val date = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
                    val dayStart = ScheduleTime.iso(date.atStartOfDay(zone).toInstant().toEpochMilli())
                    val dayEnd = ScheduleTime.iso(date.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli())
                    val activeEvents = graph.events.listActive()
                    val effective = graph.items.queryEffective(now)
                    val groups = loadGroups(now, effective, activeEvents.associateBy { it.id })
                    val reminders = ReminderStore.timesInWindow(graph.helper.readableDatabase, dayStart, dayEnd)
                    val home = indexHomeItems(results ?: effective, groups, reminders, now, zone)
                    ScheduleUiState(
                        events = if (searching) emptyList() else groups,
                        activeEvents = activeEvents,
                        todayReminders = reminders,
                        timeline = results ?: effective,
                        byPriority = home.byPriority,
                        todayIds = home.todayIds,
                        todayAudit = loadTodayAudit(dayStart, dayEnd),
                        isEmpty = results?.isEmpty() ?: groups.all { it.items.isEmpty() },
                        searchQuery = text,
                        searchResults = results,
                        hasDateFilter = start != null || end != null,
                        loaded = true
                    )
                }
            } catch (_: android.database.SQLException) {
                ScheduleUiState(searchQuery = text, hasDateFilter = start != null || end != null, loadFailed = true)
            }
        }
    }

    private fun loadGroups(now: Long, effective: List<Item>, events: Map<Long, Event>): List<EventGroup> {
        val nowIso = ScheduleTime.iso(now)
        val (overdue, upcoming) = effective.partition { it.isOverdueTask(nowIso) }
        val itemsByEvent = upcoming.groupBy { it.eventId }
        val lateByEvent = overdue.groupBy { it.eventId }
        return buildList {
            // Preserve the original event link and editing actions in both sections.
            lateByEvent.forEach { (id, items) ->
                add(group(events[id], items).copy(overdue = true))
            }
            graph.events.listWithSummary().forEach { summary ->
                // The summary view also contains empty event containers. Do not render
                // those as schedule rows: after undoing the last item, an empty row
                // would remain visible and contradict the empty-state indicator.
                val items = itemsByEvent[summary.id].orEmpty()
                if (items.isNotEmpty()) {
                    add(group(
                        event = events[summary.id],
                        items = items,
                        scheduleCount = summary.scheduleCount,
                        taskCount = summary.taskCount - lateByEvent[summary.id].orEmpty().size,
                        taskDoneCount = summary.taskDone
                    ))
                }
            }
            itemsByEvent[null]?.let { add(group(event = null, items = it)) }
        }.sortedWith(compareByDescending<EventGroup> { it.overdue }.thenBy {
            // queryEffective already orders each group's entries by their next occurrence.
            val first = it.items.first()
            first.nextOccurrence ?: first.dueAt ?: first.due
        })
    }

    fun setDone(id: Long, done: Boolean) {
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                graph.items.setDone(id, done, graph.clock.now())
                graph.items.get(id)?.let { scheduler?.sync(it) }
            }
            loadSchedule()
        }
    }

    /** 一键撤销最近一批 AI 写入；结果作为一次性事件回传 UI。 */
    fun undoLatestAiBatch() {
        viewModelScope.launch(Dispatchers.IO) {
            val undone = undoRepository?.undoLatestBatch() ?: 0
            _undoEvent.postValue(UndoEvent(undone))
            withContext(Dispatchers.Main) { loadSchedule() }
        }
    }

    /** 消费后清空一次性事件，避免旋转重放 Snackbar。 */
    fun consumeUndoEvent() {
        _undoEvent.postValue(null)
    }

    private fun group(
        event: Event?,
        items: List<Item>,
        scheduleCount: Int? = null,
        taskCount: Int? = null,
        taskDoneCount: Int? = null
    ) = EventGroup(
        event = event,
        items = items,
        scheduleCount = scheduleCount ?: items.count { it.type == ItemType.SCHEDULE },
        taskCount = taskCount ?: items.count { it.type == ItemType.TASK },
        taskDoneCount = taskDoneCount ?: items.count { it.type == ItemType.TASK && it.done }
    )

    private fun loadTodayAudit(start: String, end: String): TodayAudit {
        val counts = mutableMapOf("ai_create" to 0, "ai_ignore" to 0, "ai_update" to 0)
        graph.helper.readableDatabase.rawQuery(
            "SELECT action, COUNT(*) FROM audit_log " +
                "WHERE created_at >= ? AND created_at < ? " +
                "AND action IN ('ai_create','ai_ignore','ai_update') GROUP BY action",
            arrayOf(start, end)
        ).use { cursor ->
            while (cursor.moveToNext()) counts[cursor.getString(0)] = cursor.getInt(1)
        }
        return TodayAudit(
            createdCount = counts.getValue("ai_create"),
            ignoredCount = counts.getValue("ai_ignore"),
            updatedCount = counts.getValue("ai_update")
        )
    }
}
