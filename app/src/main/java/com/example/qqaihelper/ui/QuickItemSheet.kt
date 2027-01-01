package com.example.qqaihelper.ui

import android.app.Activity
import android.app.DatePickerDialog
import android.app.Dialog
import android.app.TimePickerDialog
import android.os.Bundle
import android.text.format.DateFormat
import android.text.format.DateUtils
import android.view.View
import android.view.WindowManager
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.os.bundleOf
import androidx.core.view.ViewCompat
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import androidx.fragment.app.DialogFragment
import androidx.fragment.app.FragmentManager
import androidx.lifecycle.AbstractSavedStateViewModelFactory
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.example.qqaihelper.HomeActivity
import com.example.qqaihelper.R
import com.example.qqaihelper.data.ItemType
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.bottomsheet.BottomSheetDialogFragment
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.launch

/** A short form over the same validated, saved-state-backed draft as the full editor. */
class QuickItemSheet : BottomSheetDialogFragment(R.layout.sheet_quick_item) {
    private val editor by lazy {
        val graph = HomeActivity.graphFor(requireContext())
        val group = requireArguments().getLong(EVENT).takeIf { it > 0 }
        // The bundled Fragment version does not supply saved-state creation extras.
        // Register against this sheet, so closing it also discards its private draft.
        ViewModelProvider(this, object : AbstractSavedStateViewModelFactory(this@QuickItemSheet, arguments) {
            override fun <T : ViewModel> create(key: String, modelClass: Class<T>, handle: SavedStateHandle): T {
                return modelClass.cast(ItemEditViewModel(
                    graph, 0L, handle,
                    initialDraft = ItemEditViewModel.Draft("", ItemType.TASK, null, false, group, ""),
                ))!!
            }
        })[ItemEditViewModel::class.java]
    }

    private val fullEditor = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            result.data?.getLongExtra(ItemEditActivity.EXTRA_ITEM_ID, 0L)?.takeIf { it > 0 }?.let(::finish)
        }
    }

    override fun onStart() {
        super.onStart()
        val sheet = requireDialog() as BottomSheetDialog
        sheet.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        sheet.behavior.state = BottomSheetBehavior.STATE_EXPANDED
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        ViewCompat.setAccessibilityPaneTitle(view, getString(R.string.quick_item_heading))
        ViewCompat.setAccessibilityHeading(view.findViewById(R.id.quickHeading), true)
        val title = view.findViewById<EditText>(R.id.quickTitle)
        val status = view.findViewById<TextView>(R.id.quickStatus)
        val full = view.findViewById<TextView>(R.id.quickFullEdit)
        val save = view.findViewById<TextView>(R.id.quickSave)
        val due = view.findViewById<TextView>(R.id.quickDue)
        val reminder = view.findViewById<TextView>(R.id.quickReminder)
        val clearDue = view.findViewById<View>(R.id.quickClearDue)
        val clearReminder = view.findViewById<View>(R.id.quickClearReminder)
        val controls = listOf(title, full, save, due, reminder, clearDue, clearReminder)
        val group = view.findViewById<TextView>(R.id.quickGroup)
        title.doAfterTextChanged { editor.setTitle(it?.toString().orEmpty()) }
        full.setOnClickListener {
            val draft = editor.state.value.draft ?: return@setOnClickListener
            fullEditor.launch(ItemEditActivity.createIntent(
                requireContext(), 0L, eventId = draft.eventId, initialDraft = draft,
            ))
        }
        save.setOnClickListener { editor.save() }
        clearDue.setOnClickListener { editor.setDue(null) }
        clearReminder.setOnClickListener { editor.setReminderAt(null) }
        due.setOnClickListener { pickTime(reminder = false) }
        reminder.setOnClickListener { pickTime(reminder = true) }
        childFragmentManager.setFragmentResultListener(QuickDateTimeDialog.RESULT, viewLifecycleOwner) { _, data ->
            val millis = data.getLong(QuickDateTimeDialog.TIME)
            if (data.getBoolean(QuickDateTimeDialog.REMINDER)) editor.setReminderAt(millis)
            else editor.setDue(millis)
        }

        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                editor.state.collect { state ->
                    if (state.saved) {
                        if (state.reminderFailed) {
                            Toast.makeText(requireContext(), R.string.item_edit_reminder_failed, Toast.LENGTH_LONG).show()
                        }
                        finish(requireNotNull(state.savedItemId))
                        return@collect
                    }
                    val draft = state.draft
                    isCancelable = !state.saving
                    (dialog as? BottomSheetDialog)?.behavior?.isDraggable = !state.saving
                    controls.forEach { it.isEnabled = draft != null && !state.saving }
                    save.setText(if (state.saving) R.string.item_edit_saving else R.string.item_edit_save)
                    val message = when (state.error) {
                        ItemEditViewModel.Error.TITLE -> R.string.item_edit_title_required
                        ItemEditViewModel.Error.PAST -> R.string.item_create_future_required
                        ItemEditViewModel.Error.REMINDER_REQUIRED -> R.string.item_edit_reminder_required
                        ItemEditViewModel.Error.REMINDER_PAST -> R.string.item_edit_reminder_past
                        ItemEditViewModel.Error.EVENT -> R.string.item_edit_event_invalid
                        ItemEditViewModel.Error.LOAD -> R.string.item_edit_load_failed
                        null -> null
                        else -> R.string.item_edit_save_failed
                    }
                    status.isVisible = message != null
                    message?.let(status::setText)
                    if (draft == null) return@collect
                    if (title.text.toString() != draft.title) {
                        title.setText(draft.title)
                        title.setSelection(draft.title.length)
                    }
                    val groupName = state.events.firstOrNull { it.id == draft.eventId }?.title
                        ?: arguments?.getString(GROUP_TITLE)
                    group.isVisible = draft.eventId != null && !groupName.isNullOrBlank()
                    if (group.isVisible) group.text = getString(R.string.quick_item_group, groupName)
                    due.text = draft.due?.let { getString(R.string.quick_item_due_value, formatTime(it)) }
                        ?: getString(R.string.quick_item_due)
                    reminder.text = draft.reminderAt?.let { getString(R.string.quick_item_reminder_value, formatTime(it)) }
                        ?: getString(R.string.item_edit_add_reminder)
                    clearDue.isVisible = draft.due != null
                    clearReminder.isVisible = draft.reminderAt != null
                }
            }
        }
    }

    private fun formatTime(value: Long) = DateUtils.formatDateTime(
        requireContext(), value, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_ABBREV_MONTH,
    )

    private fun pickTime(reminder: Boolean) {
        val draft = editor.state.value.draft ?: return
        val time = (if (reminder) draft.reminderAt else draft.due) ?: System.currentTimeMillis() + 3_600_000L
        QuickDateTimeDialog.open(childFragmentManager, time, reminder)
    }

    private fun finish(id: Long) {
        parentFragmentManager.setFragmentResult(SAVED, bundleOf(ItemEditActivity.EXTRA_ITEM_ID to id))
        dismiss()
    }

    companion object {
        const val SAVED = "quick_item_saved"
        private const val TAG = "quick_item"
        private const val EVENT = "event"
        private const val GROUP_TITLE = "group_title"

        fun show(manager: FragmentManager, eventId: Long?, eventTitle: String?) {
            if (!manager.isStateSaved && manager.findFragmentByTag(TAG) == null) {
                QuickItemSheet().apply {
                    arguments = bundleOf(EVENT to (eventId ?: 0L), GROUP_TITLE to eventTitle)
                }.showNow(manager, TAG)
            }
        }
    }
}

/** Only commit a selection once both dialogs have been confirmed, including after rotation. */
class QuickDateTimeDialog : DialogFragment() {
    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
        val time = requireArguments().getLong(TIME)
        val zone = ZoneId.systemDefault()
        val initial = Instant.ofEpochMilli(time).atZone(zone)
        val reminder = requireArguments().getBoolean(REMINDER)
        val epochDay = requireArguments().takeIf { it.containsKey(DAY) }?.getLong(DAY)
        if (epochDay == null) {
            return DatePickerDialog(requireContext(), { _, year, month, day ->
                val date = LocalDate.of(year, month + 1, day)
                open(parentFragmentManager, time, reminder, date.toEpochDay())
            }, initial.year, initial.monthValue - 1, initial.dayOfMonth)
        }
        return TimePickerDialog(requireContext(), { _, hour, minute ->
            val selected = LocalDate.ofEpochDay(epochDay).atTime(hour, minute).atZone(zone)
            parentFragmentManager.setFragmentResult(
                RESULT, bundleOf(TIME to selected.toInstant().toEpochMilli(), REMINDER to reminder),
            )
        }, initial.hour, initial.minute, DateFormat.is24HourFormat(requireContext()))
    }

    companion object {
        const val RESULT = "quick_item_time"
        const val TIME = "time"
        const val REMINDER = "reminder"
        private const val DAY = "day"

        fun open(manager: FragmentManager, millis: Long, reminder: Boolean, day: Long? = null) {
            val tag = if (day == null) DAY else TIME
            if (manager.isStateSaved || manager.findFragmentByTag(tag) != null) return
            QuickDateTimeDialog().apply {
                arguments = bundleOf(TIME to millis, REMINDER to reminder).apply {
                    if (day != null) putLong(DAY, day)
                }
            }.showNow(manager, tag)
        }
    }
}
