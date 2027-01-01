package com.example.qqaihelper.ui

import android.content.res.ColorStateList
import android.os.Bundle
import android.text.format.DateFormat
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.core.view.ViewCompat
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.example.qqaihelper.HomeActivity
import com.example.qqaihelper.R
import com.example.qqaihelper.data.ConversationSession
import com.example.qqaihelper.data.ConversationStore
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.bottomsheet.BottomSheetDialogFragment
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Date
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.launch

/** A search never changes the scope of Clear all. Keep that action out of filtered results. */
class ConversationHistorySheet : BottomSheetDialogFragment(R.layout.sheet_conversation_history) {
    private val model by lazy { ChatRuntime.viewModel(requireActivity()) }
    private var confirmation: AlertDialog? = null

    override fun onStart() {
        super.onStart()
        val sheet = requireDialog() as BottomSheetDialog
        @Suppress("DEPRECATION")
        sheet.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        sheet.behavior.state = BottomSheetBehavior.STATE_EXPANDED
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        ViewCompat.setAccessibilityPaneTitle(view, getString(R.string.chat_history_button))
        ViewCompat.setAccessibilityHeading(view.findViewById(R.id.historyTitle), true)
        val search = view.findViewById<EditText>(R.id.historySearch)
        val clear = view.findViewById<View>(R.id.historyClearAll)
        val empty = view.findViewById<TextView>(R.id.historyEmpty)
        val busy = view.findViewById<TextView>(R.id.historyBusy)
        val list = view.findViewById<RecyclerView>(R.id.historySessions)
        val zone = ZoneId.systemDefault()
        val today = Instant.ofEpochMilli(HomeActivity.graphFor(requireContext()).clock.now()).atZone(zone).toLocalDate()
        val adapter = HistoryAdapter(today, ::open, ::confirm)
        list.layoutManager = LinearLayoutManager(requireContext())
        list.adapter = adapter
        list.itemAnimator = null
        view.findViewById<View>(R.id.historyClose).setOnClickListener { dismiss() }
        clear.setOnClickListener { if (search.text.isBlank()) confirm(null) }

        fun render(resetScroll: Boolean) {
            val state = model.state.value
            val notice = state.historyNotice()
            val query = search.text.toString().trim()
            val results = historyRows(state, query, zone, getString(R.string.chat_default_title))
            busy.isVisible = notice != null
            if (notice != null) busy.setText(notice)
            clear.isVisible = query.isEmpty() && state.sessions.isNotEmpty()
            clear.isEnabled = notice == null
            empty.isVisible = results.isEmpty() && !state.loading
            empty.setText(if (query.isEmpty()) R.string.chat_history_empty else R.string.chat_history_none)
            adapter.submitList(results) {
                if (resetScroll && results.isNotEmpty()) list.scrollToPosition(0)
            }
        }
        search.doAfterTextChanged { render(resetScroll = true) }
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                // Streaming message chunks do not require re-filtering every session title.
                model.state.distinctUntilChangedBy { Triple(it.sessions, it.sessionId, it.historyNotice()) }
                    .collect { render(resetScroll = false) }
            }
        }
    }

    private fun open(session: ConversationSession) {
        val state = model.state.value
        if (state.historyNotice() != null || session !in state.sessions) return
        if (session.id != state.sessionId) model.selectConversation(session.id)
        dismiss()
    }

    private fun confirm(session: ConversationSession?) {
        val state = model.state.value
        if (state.historyNotice() != null || confirmation?.isShowing == true) return
        val all = state.sessions
        if (all.isEmpty() || (session != null && session !in all)) return
        val message = if (session == null) {
            resources.getQuantityString(R.plurals.chat_history_clear_body, all.size, all.size)
        } else getString(R.string.chat_history_delete_body, session.title)
        confirmation = MaterialAlertDialogBuilder(requireContext())
            .setTitle(if (session == null) R.string.chat_history_clear_title else R.string.chat_history_delete_title)
            .setMessage(message)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(if (session == null) R.string.chat_history_clear_all else R.string.chat_history_delete) { _, _ ->
                val latest = model.state.value
                val notice = latest.historyNotice()
                if (notice != null || latest.sessions != all) {
                    Toast.makeText(requireContext(), notice ?: R.string.chat_history_changed, Toast.LENGTH_SHORT).show()
                } else {
                    if (session == null) model.clearHistory() else model.deleteConversation(session.id)
                    dismiss()
                }
            }
            .show()
    }

    override fun onDestroyView() {
        confirmation?.dismiss()
        confirmation = null
        super.onDestroyView()
    }
}

internal fun ConversationViewModel.State.historyNotice(): Int? = when {
    sending -> R.string.chat_history_busy
    importing -> R.string.chat_history_importing
    loading -> R.string.chat_history_loading
    else -> null
}

internal data class HistoryRow(
    val session: ConversationSession,
    val heading: LocalDate?,
    val current: Boolean,
    val enabled: Boolean,
)

internal fun ConversationSession.displayTitle(defaultTitle: String): String =
    if (!customTitle && title == ConversationStore.DEFAULT_TITLE) defaultTitle else title

/** Sessions are already newest first. Group after filtering, using local calendar days across DST. */
internal fun historyRows(
    state: ConversationViewModel.State,
    query: String,
    zone: ZoneId,
    defaultTitle: String = ConversationStore.DEFAULT_TITLE,
): List<HistoryRow> {
    var previous: LocalDate? = null
    val enabled = state.historyNotice() == null
    return state.sessions.mapNotNull { session ->
        val title = session.displayTitle(defaultTitle)
        if (!title.contains(query, ignoreCase = true)) return@mapNotNull null
        val date = Instant.ofEpochMilli(session.updatedAt).atZone(zone).toLocalDate()
        val heading = date.takeUnless { it == previous }
        previous = date
        val display = if (title == session.title) session else session.copy(title = title)
        HistoryRow(display, heading, state.sessionId == session.id, enabled)
    }
}

private class HistoryAdapter(
    private val today: LocalDate,
    private val open: (ConversationSession) -> Unit,
    private val remove: (ConversationSession) -> Unit,
) : ListAdapter<HistoryRow, HistoryAdapter.Holder>(object : DiffUtil.ItemCallback<HistoryRow>() {
    override fun areItemsTheSame(old: HistoryRow, new: HistoryRow) = old.session.id == new.session.id
    override fun areContentsTheSame(old: HistoryRow, new: HistoryRow) = old == new
}) {
    class Holder(view: View) : RecyclerView.ViewHolder(view) {
        val day: TextView = view.findViewById(R.id.historyDay)
        val row: View = view.findViewById(R.id.historyRow)
        val title: TextView = view.findViewById(R.id.historySessionTitle)
        val time: TextView = view.findViewById(R.id.historyTime)
        val body: View = view.findViewById(R.id.historyOpen)
        val delete: View = view.findViewById(R.id.historyDelete)
        val dates: DateTimeFormatter = DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM)
            .withLocale(view.resources.configuration.locales[0])
        val times = DateFormat.getTimeFormat(view.context)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
        val row = LayoutInflater.from(parent.context).inflate(R.layout.row_conversation_history, parent, false)
        return Holder(row).also { ViewCompat.setAccessibilityHeading(it.day, true) }
    }

    override fun onBindViewHolder(holder: Holder, position: Int) = with(holder) {
        val item = getItem(position)
        val context = itemView.context
        day.isVisible = item.heading != null
        day.text = when (item.heading) {
            null -> null
            today -> context.getString(R.string.chat_history_today)
            today.minusDays(1) -> context.getString(R.string.chat_history_yesterday)
            else -> dates.format(item.heading)
        }
        row.backgroundTintList = ColorStateList.valueOf(
            context.getColor(if (item.current) R.color.notify_chip else R.color.notify_card),
        )
        title.text = item.session.title
        val stamp = times.format(Date(item.session.updatedAt))
        time.text = if (item.current) context.getString(R.string.chat_history_active, stamp) else stamp
        body.isSelected = item.current
        body.setOnClickListener { open(item.session) }
        body.setOnLongClickListener { remove(item.session); true }
        body.isEnabled = item.enabled
        delete.contentDescription = context.getString(R.string.chat_history_delete_item, item.session.title)
        delete.setOnClickListener { remove(item.session) }
        delete.isVisible = item.enabled
    }
}
