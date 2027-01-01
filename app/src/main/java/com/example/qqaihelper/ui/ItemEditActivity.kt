package com.example.qqaihelper.ui

import android.app.DatePickerDialog
import android.app.Dialog
import android.app.TimePickerDialog
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.text.format.DateFormat
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.LinearLayout
import android.widget.RadioGroup
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import androidx.fragment.app.DialogFragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.example.qqaihelper.HomeActivity
import com.example.qqaihelper.R
import com.example.qqaihelper.data.ItemChangeHistory
import com.example.qqaihelper.data.NotificationChangeKind
import com.example.qqaihelper.data.ItemType
import com.example.qqaihelper.data.ScheduleTime
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.util.Date
import kotlinx.coroutines.launch

class ItemEditActivity : AppCompatActivity() {
    private val zone = ZoneId.systemDefault()
    private val itemId by lazy { intent.getLongExtra(EXTRA_ITEM_ID, 0) }
    private val viewModel: ItemEditViewModel by viewModels {
        viewModelFactory {
            initializer {
                ItemEditViewModel(
                    HomeActivity.graphFor(this@ItemEditActivity), itemId, createSavedStateHandle(), zone,
                    intent.getLongExtra(EXTRA_DRAFT_ID, 0L).takeIf { it > 0 },
                    intent.getLongExtra(EXTRA_CHANGE_TARGET, 0L).takeIf { it > 0 },
                    initialEventId = intent.getLongExtra(EXTRA_EVENT_ID, 0L).takeIf { it > 0 },
                    initialDraft = intent.getBundleExtra(EXTRA_INITIAL_DRAFT)?.toItemEditDraft(),
                )
            }
        }
    }

    private var rendering = false
    private var openConfirmationOnLoad = false
    private var eventChoices = emptyList<Pair<Long?, String>>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        openConfirmationOnLoad = savedInstanceState?.getBoolean(OPEN_CONFIRMATION)
            ?: intent.getBooleanExtra(EXTRA_CONFIRM_INFERRED, false)
        enableEdgeToEdge()
        setContentView(R.layout.activity_item_edit)
        if (itemId == 0L && !intent.hasExtra(EXTRA_DRAFT_ID)) {
            findViewById<TextView>(R.id.itemEditHeading).setText(R.string.item_create_heading)
        }
        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.itemEditRoot)) { view, windowInsets ->
            val padding = windowInsets.getInsets(WindowInsetsCompat.Type.systemBars() or
                WindowInsetsCompat.Type.displayCutout() or WindowInsetsCompat.Type.ime())
            view.setPadding(padding.left, padding.top, padding.right, padding.bottom)
            windowInsets
        }

        val back = object : OnBackPressedCallback(false) {
            override fun handleOnBackPressed() = Unit
        }
        onBackPressedDispatcher.addCallback(this, back)
        findViewById<View>(R.id.itemEditClose).setOnClickListener { if (!viewModel.state.value.saving) finish() }
        findViewById<View>(R.id.itemEditSave).setOnClickListener {
            val state = viewModel.state.value
            if (state.changeKind == NotificationChangeKind.CANCEL) {
                MaterialAlertDialogBuilder(this)
                    .setMessage(getString(R.string.item_edit_confirm_cancel, state.changeTarget?.title))
                    .setNegativeButton(android.R.string.cancel, null)
                    .setPositiveButton(android.R.string.ok) { _, _ -> viewModel.save() }.show()
            } else viewModel.save()
        }
        findViewById<View>(R.id.itemEditDelete).setOnClickListener {
            val title = viewModel.state.value.persistedTitle ?: return@setOnClickListener
            MaterialAlertDialogBuilder(this)
                .setTitle(R.string.item_edit_delete_title)
                .setMessage(getString(R.string.item_edit_delete_message, title))
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.item_edit_delete) { _, _ -> viewModel.delete() }
                .show()
        }
        findViewById<View>(R.id.itemEditDate).setOnClickListener { showPicker(ItemEditPickerDialog.DATE) }
        findViewById<View>(R.id.itemEditTime).setOnClickListener { showPicker(ItemEditPickerDialog.TIME) }
        findViewById<View>(R.id.itemEditConfirmDue).setOnClickListener { showPicker(ItemEditPickerDialog.SHORTCUT) }
        findViewById<View>(R.id.itemEditReminderDate).setOnClickListener { showPicker(ItemEditPickerDialog.REMINDER_DATE) }
        findViewById<View>(R.id.itemEditReminderTime).setOnClickListener { showPicker(ItemEditPickerDialog.REMINDER_TIME) }
        findViewById<View>(R.id.itemEditAddReminder).setOnClickListener { viewModel.addReminder() }
        val reminderFrequency = findViewById<Spinner>(R.id.itemEditReminderFrequency)
        reminderFrequency.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_item, listOf(
            R.string.item_edit_reminder_once, R.string.item_edit_reminder_daily,
            R.string.item_edit_reminder_weekly, R.string.item_edit_reminder_monthly
        ).map(::getString)).apply { setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item) }
        reminderFrequency.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>, view: View?, position: Int, id: Long) {
                if (!rendering) viewModel.setReminderFrequency(listOf("ONCE", "DAILY", "WEEKLY", "MONTHLY")[position])
            }
            override fun onNothingSelected(parent: AdapterView<*>) = Unit
        }
        findViewById<TextInputEditText>(R.id.itemEditTitle).doAfterTextChanged {
            if (!rendering) viewModel.setTitle(it?.toString().orEmpty())
        }
        findViewById<TextInputEditText>(R.id.itemEditContent).doAfterTextChanged {
            if (!rendering) viewModel.setContent(it?.toString().orEmpty())
        }
        findViewById<RadioGroup>(R.id.itemEditType).setOnCheckedChangeListener { _, checkedId ->
            if (!rendering) when (checkedId) {
                R.id.itemEditSchedule -> viewModel.setType(ItemType.SCHEDULE)
                R.id.itemEditTask -> viewModel.setType(ItemType.TASK)
                R.id.itemEditMemo -> viewModel.setType(ItemType.MEMO)
            }
        }
        findViewById<Spinner>(R.id.itemEditEvent).onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>, view: View?, position: Int, id: Long) {
                if (!rendering) eventChoices.getOrNull(position)?.let { viewModel.setEvent(it.first) }
            }
            override fun onNothingSelected(parent: AdapterView<*>) = Unit
        }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.state.collect { state ->
                    back.isEnabled = state.saving
                    if (state.deleted) {
                        if (state.reminderFailed) {
                            Toast.makeText(this@ItemEditActivity, R.string.item_edit_reminder_failed, Toast.LENGTH_LONG).show()
                        }
                        setResult(RESULT_OK, Intent().putExtra(EXTRA_DELETED_ITEM_ID, requireNotNull(state.deletedItemId)))
                        finish()
                    } else if (state.saved) {
                        if (state.reminderFailed) {
                            Toast.makeText(this@ItemEditActivity, R.string.item_edit_reminder_failed, Toast.LENGTH_LONG).show()
                        }
                        setResult(RESULT_OK, Intent().apply {
                            putExtra(EXTRA_ITEM_ID, requireNotNull(state.savedItemId))
                            state.savedMove?.let {
                                putExtra(EXTRA_MOVED_FROM, it.from ?: 0L)
                                putExtra(EXTRA_MOVED_TO, it.to ?: 0L)
                            }
                        })
                        finish()
                    } else {
                        render(state)
                        if (openConfirmationOnLoad && state.draft != null) {
                            openConfirmationOnLoad = false
                            if (state.draft.dueInferred) showPicker(ItemEditPickerDialog.SHORTCUT)
                        }
                    }
                }
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putBoolean(OPEN_CONFIRMATION, openConfirmationOnLoad)
        super.onSaveInstanceState(outState)
    }

    private fun render(state: ItemEditViewModel.State) {
        val draft = state.draft
        findViewById<View>(R.id.itemEditForm).isVisible = draft != null
        findViewById<View>(R.id.itemEditSave).isVisible = draft != null
        findViewById<View>(R.id.itemEditDelete).isVisible = itemId > 0L && draft != null && state.changeTarget == null
        findViewById<View>(R.id.itemEditDelete).isEnabled = !state.saving
        findViewById<View>(R.id.itemEditClose).isEnabled = !state.saving
        val message = when (state.error) {
            ItemEditViewModel.Error.UNAVAILABLE -> R.string.item_edit_unavailable
            ItemEditViewModel.Error.INVALID_PROPOSAL -> R.string.draft_proposal_invalid
            ItemEditViewModel.Error.LOAD -> R.string.item_edit_load_failed
            ItemEditViewModel.Error.DUE -> R.string.item_edit_due_required
            ItemEditViewModel.Error.PAST -> R.string.item_create_future_required
            ItemEditViewModel.Error.EVENT -> R.string.item_edit_event_invalid
            ItemEditViewModel.Error.CONFLICT -> R.string.item_edit_conflict
            ItemEditViewModel.Error.RECURRENCE -> R.string.item_edit_recurrence_invalid
            ItemEditViewModel.Error.REMINDER_REQUIRED -> R.string.item_edit_reminder_required
            ItemEditViewModel.Error.REMINDER_PAST -> R.string.item_edit_reminder_past
            ItemEditViewModel.Error.SAVE -> R.string.item_edit_save_failed
            ItemEditViewModel.Error.DELETE -> R.string.item_edit_delete_failed
            else -> R.string.item_edit_loading.takeIf { draft == null }
        }
        findViewById<TextView>(R.id.itemEditStatus).apply {
            isVisible = message != null
            message?.let(::setText)
        }
        if (draft == null) return

        rendering = true
        try {
            val enabled = !state.saving && state.changeKind != NotificationChangeKind.CANCEL
            state.changeTarget?.let { original ->
                findViewById<TextView>(R.id.itemEditHeading).text = getString(
                    R.string.item_edit_confirm_change, getString(when (state.changeKind) {
                        NotificationChangeKind.CANCEL -> R.string.item_edit_history_canceled
                        NotificationChangeKind.SUPPLEMENT -> R.string.item_edit_history_supplemented
                        NotificationChangeKind.RESCHEDULE -> R.string.item_edit_history_rescheduled
                        else -> R.string.item_edit_history_replaced
                    }), original.title
                )
            }
            findViewById<TextInputLayout>(R.id.itemEditTitleLayout).error =
                getString(R.string.item_edit_title_required).takeIf { state.error == ItemEditViewModel.Error.TITLE }
            val title = findViewById<TextInputEditText>(R.id.itemEditTitle)
            title.renderText(draft.title, enabled)
            if (state.error == ItemEditViewModel.Error.TITLE) {
                title.requestFocus()
                findViewById<View>(R.id.itemEditScroll).scrollTo(0, 0)
            }
            findViewById<TextInputEditText>(R.id.itemEditContent).renderText(draft.content, enabled)
            val source = listOfNotNull(
                state.sourceApp?.takeIf(String::isNotBlank),
                state.sourceSender?.takeIf(String::isNotBlank),
            ).joinToString(" · ")
            findViewById<TextView>(R.id.itemEditSource).apply {
                isVisible = source.isNotEmpty()
                if (source.isNotEmpty()) text = getString(R.string.item_edit_source_detail, source)
            }
            findViewById<TextView>(R.id.itemEditChangeHistoryEmpty).isVisible = state.changeHistory.isEmpty()
            findViewById<TextView>(R.id.itemEditChangeHistory).apply {
                isVisible = state.changeHistory.isNotEmpty()
                if (state.changeHistory.isNotEmpty()) {
                    text = state.changeHistory.joinToString("\n\n", transform = ::formatHistoryEntry)
                }
            }
            val radio = findViewById<RadioGroup>(R.id.itemEditType)
            radio.check(when (draft.type) {
                ItemType.SCHEDULE -> R.id.itemEditSchedule
                ItemType.TASK -> R.id.itemEditTask
                ItemType.MEMO -> R.id.itemEditMemo
            })
            for (i in 0 until radio.childCount) radio.getChildAt(i).isEnabled = enabled
            val due = draft.due?.let(::Date)
            findViewById<MaterialButton>(R.id.itemEditDate).apply {
                isEnabled = enabled
                text = due?.let { DateFormat.getDateFormat(context).format(it) } ?: getString(R.string.item_edit_date)
            }
            findViewById<MaterialButton>(R.id.itemEditTime).apply {
                isEnabled = enabled
                text = due?.let { DateFormat.getTimeFormat(context).format(it) } ?: getString(R.string.item_edit_time)
            }
            findViewById<View>(R.id.itemEditConfirmDue).apply {
                isVisible = draft.dueInferred
                isEnabled = enabled
            }
            findViewById<TextView>(R.id.itemEditDueRaw).apply {
                val raw = state.dueRaw?.takeUnless { it.isBlank() }
                isVisible = raw != null
                raw?.let { text = getString(R.string.item_edit_due_source, it) }
            }
            val reminderSection = findViewById<View>(R.id.itemEditReminderSection)
            reminderSection.isVisible = draft.type == ItemType.TASK
            if (draft.type == ItemType.TASK) {
                val reminderList = findViewById<LinearLayout>(R.id.itemEditExistingReminders)
                reminderList.removeAllViews()
                val reminders = state.reminders.filter { it.status in setOf("scheduled", "paused") }
                if (reminders.isEmpty()) {
                    reminderList.addView(TextView(this@ItemEditActivity).apply {
                        setText(R.string.item_edit_no_reminders)
                    })
                } else reminders.forEach { reminder ->
                    val at = runCatching { Date(ScheduleTime.epoch(reminder.triggerAt)) }.getOrNull()
                    val date = at?.let { DateFormat.getDateFormat(this).format(it) }.orEmpty()
                    val time = at?.let { DateFormat.getTimeFormat(this).format(it) }.orEmpty()
                    val recurrence = when {
                        reminder.recurrenceRule == null -> ""
                        reminder.recurrenceRule == "FREQ=DAILY" -> getString(R.string.item_edit_reminder_daily)
                        reminder.recurrenceRule.startsWith("FREQ=WEEKLY;") -> getString(R.string.item_edit_reminder_weekly)
                        else -> getString(R.string.item_edit_reminder_monthly)
                    }
                    val summary = getString(R.string.item_edit_reminder_summary, date, time,
                        (if (!reminder.explicit) getString(R.string.item_edit_reminder_deadline) else "") +
                            (if (recurrence.isEmpty()) "" else getString(R.string.item_edit_reminder_recurrence, recurrence)) +
                            if (reminder.status == "paused") getString(R.string.item_edit_reminder_paused) else "")
                    reminderList.addView(LinearLayout(this@ItemEditActivity).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = android.view.Gravity.CENTER_VERTICAL
                        addView(TextView(this@ItemEditActivity).apply { text = summary },
                            LinearLayout.LayoutParams(0, -2, 1f))
                        addView(MaterialButton(this@ItemEditActivity).apply {
                            setText(R.string.item_edit_reminder_cancel)
                            contentDescription = getString(R.string.item_edit_reminder_cancel_named, date, time)
                            setOnClickListener { viewModel.cancelReminder(reminder.id) }
                        })
                    })
                }
                val reminderDate = draft.reminderAt?.let(::Date)
                findViewById<MaterialButton>(R.id.itemEditReminderDate).apply {
                    isEnabled = enabled
                    text = reminderDate?.let { DateFormat.getDateFormat(context).format(it) }
                        ?: getString(R.string.item_edit_reminder_date)
                }
                findViewById<MaterialButton>(R.id.itemEditReminderTime).apply {
                    isEnabled = enabled
                    text = reminderDate?.let { DateFormat.getTimeFormat(context).format(it) }
                        ?: getString(R.string.item_edit_reminder_time)
                }
                findViewById<Spinner>(R.id.itemEditReminderFrequency).apply {
                    isEnabled = enabled
                    val frequency = listOf("ONCE", "DAILY", "WEEKLY", "MONTHLY").indexOf(draft.reminderFrequency).coerceAtLeast(0)
                    if (selectedItemPosition != frequency) setSelection(frequency, false)
                }
                findViewById<View>(R.id.itemEditAddReminder).isEnabled = enabled
            }
            findViewById<Spinner>(R.id.itemEditEvent).apply {
                isEnabled = enabled && state.changeTarget == null
                val defaultEvent = if (state.createsEventByDefault) R.string.draft_new_event else R.string.item_edit_uncategorized
                val choices = buildList<Pair<Long?, String>> {
                    add(null to getString(defaultEvent))
                    for (event in state.events) {
                        val label = if (event.status == "active") event.title else
                            getString(R.string.event_edit_candidate, event.title, getString(R.string.event_edit_archived))
                        add(event.id to label)
                    }
                    if (draft.eventId != null && none { it.first == draft.eventId }) {
                        add(draft.eventId to getString(R.string.group_unavailable))
                    }
                }
                if (eventChoices != choices) {
                    eventChoices = choices
                    adapter = ArrayAdapter(this@ItemEditActivity, android.R.layout.simple_spinner_item, choices.map { it.second })
                        .apply { setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item) }
                }
                val selection = choices.indexOfFirst { it.first == draft.eventId }.coerceAtLeast(0)
                if (selectedItemPosition != selection) setSelection(selection, false)
            }
            findViewById<MaterialButton>(R.id.itemEditSave).apply {
                isEnabled = !state.saving
                setText(when {
                    state.saving -> R.string.item_edit_saving
                    state.changeKind == NotificationChangeKind.CANCEL -> R.string.item_edit_cancel_action
                    else -> R.string.item_edit_save
                })
            }
        } finally {
            rendering = false
        }
    }

    private fun formatHistoryEntry(entry: ItemChangeHistory): String = buildList {
        val action = when (entry.action) {
            "created" -> getString(R.string.item_edit_history_created)
            "updated" -> getString(R.string.item_edit_history_updated)
            "notification_supplement" -> getString(R.string.item_edit_history_supplemented)
            "notification_replace" -> getString(R.string.item_edit_history_replaced)
            "notification_reschedule" -> getString(R.string.item_edit_history_rescheduled)
            "notification_cancel" -> getString(R.string.item_edit_history_canceled)
            "completed" -> getString(R.string.item_edit_history_completed)
            "reopened" -> getString(R.string.item_edit_history_reopened)
            "deleted" -> getString(R.string.item_edit_history_deleted)
            "ai_undo" -> getString(R.string.item_edit_history_undo)
            "restored" -> getString(R.string.item_edit_history_restored)
            else -> entry.action
        }
        val time = runCatching { formatTimestamp(ScheduleTime.epoch(entry.createdAt)) }
            .getOrDefault(entry.createdAt)
        add(getString(R.string.item_edit_history_event, action, time))
        val sender = runCatching { JSONObject(requireNotNull(entry.afterJson))
            .optString("changeSourceSender").takeUnless { it == "null" || it.isBlank() } }.getOrNull()
        val source = listOfNotNull(entry.source, sender).joinToString(" · ").takeIf(String::isNotBlank)
        val actor = when (entry.actor) {
            "user" -> getString(R.string.item_edit_history_user)
            "notification" -> getString(R.string.item_edit_history_notification)
            else -> entry.actor?.takeIf(String::isNotBlank)
        }
        if (source != null || actor != null) {
            add(getString(R.string.item_edit_history_actor, source.orEmpty(), actor.orEmpty()).trim(' ', '·'))
        }
        entry.beforeJson?.let(::formatSnapshot)?.takeIf(String::isNotBlank)?.let {
            add(getString(R.string.item_edit_history_before, it))
        }
        entry.afterJson?.let(::formatSnapshot)?.takeIf(String::isNotBlank)?.let {
            add(getString(R.string.item_edit_history_after, it))
        }
    }.joinToString("\n")

    private fun formatSnapshot(json: String): String {
        val snapshot = runCatching { JSONObject(json) }.getOrNull() ?: return json
        return buildList {
            snapshot.optString("title").takeIf { it.isNotBlank() }?.let {
                add(getString(R.string.item_edit_history_title_value, it))
            }
            snapshot.optString("type").takeIf { it.isNotBlank() }?.let { rawType ->
                val label = when (runCatching { ItemType.valueOf(rawType.uppercase()) }.getOrNull()) {
                    ItemType.SCHEDULE -> getString(R.string.item_edit_schedule)
                    ItemType.TASK -> getString(R.string.item_edit_task)
                    ItemType.MEMO -> getString(R.string.item_edit_memo)
                    null -> rawType
                }
                add(getString(R.string.item_edit_history_type_value, label))
            }
            if (!snapshot.isNull("dueAt")) {
                val dueText = snapshot.optString("dueAt")
                val due = runCatching { formatTimestamp(ScheduleTime.epoch(dueText)) }.getOrDefault(dueText)
                add(getString(R.string.item_edit_history_due_value, due))
            }
            if (!snapshot.isNull("content")) {
                snapshot.optString("content").takeIf { it.isNotBlank() }?.let {
                    add(getString(R.string.item_edit_history_content_value, it))
                }
            }
        }.joinToString(" · ")
    }

    private fun formatTimestamp(epoch: Long): String {
        val date = Date(epoch)
        return DateFormat.getDateFormat(this).format(date) + " " + DateFormat.getTimeFormat(this).format(date)
    }

    private fun TextInputEditText.renderText(value: String, enabled: Boolean) {
        if (text.toString() != value) setText(value)
        isEnabled = enabled
    }

    private fun showPicker(kind: Int) {
        val manager = supportFragmentManager
        if (!manager.isStateSaved && manager.findFragmentByTag(PICKER_TAG) == null) {
            val draft = viewModel.state.value.draft
            val initial = if (kind == ItemEditPickerDialog.REMINDER_DATE || kind == ItemEditPickerDialog.REMINDER_TIME)
                draft?.reminderAt ?: System.currentTimeMillis() + 3_600_000L else draft?.due
            ItemEditPickerDialog.create(kind, initial).showNow(manager, PICKER_TAG)
        }
    }

    internal fun pickDate(date: LocalDate) {
        val time = pickerStart().toLocalTime()
        viewModel.setDue(date.atTime(time).atZone(zone).toInstant().toEpochMilli())
    }

    internal fun pickTime(time: LocalTime) {
        val date = pickerStart().toLocalDate()
        viewModel.setDue(date.atTime(time).atZone(zone).toInstant().toEpochMilli())
    }

    internal fun pickShortcut(shortcut: ItemEditViewModel.Shortcut) = viewModel.applyShortcut(shortcut)

    internal fun pickReminderDate(date: LocalDate) {
        val current = Instant.ofEpochMilli(viewModel.state.value.draft?.reminderAt ?: System.currentTimeMillis() + 3_600_000L).atZone(zone)
        viewModel.setReminderAt(date.atTime(current.hour, current.minute).atZone(zone).toInstant().toEpochMilli())
    }

    internal fun pickReminderTime(time: LocalTime) {
        val current = Instant.ofEpochMilli(viewModel.state.value.draft?.reminderAt ?: System.currentTimeMillis() + 3_600_000L).atZone(zone)
        viewModel.setReminderAt(current.toLocalDate().atTime(time).atZone(zone).toInstant().toEpochMilli())
    }

    private fun pickerStart() = Instant.ofEpochMilli(viewModel.state.value.draft?.due ?: System.currentTimeMillis()).atZone(zone)

    companion object {
        const val EXTRA_ITEM_ID = "item_id"
        const val EXTRA_DELETED_ITEM_ID = "deleted_item_id"
        internal const val EXTRA_MOVED_FROM = "moved_from_event"
        internal const val EXTRA_MOVED_TO = "moved_to_event"
        private const val EXTRA_EVENT_ID = "initial_event_id"
        private const val EXTRA_INITIAL_DRAFT = "initial_draft"
        private const val EXTRA_DRAFT_ID = "draft_id"
        private const val EXTRA_CHANGE_TARGET = "change_target"
        private const val EXTRA_CONFIRM_INFERRED = "confirm_inferred"
        private const val OPEN_CONFIRMATION = "open_confirmation"
        private const val PICKER_TAG = "item_edit_picker"

        fun createDraftIntent(context: Context, draftId: Long, targetId: Long? = null): Intent =
            Intent(context, ItemEditActivity::class.java).putExtra(EXTRA_DRAFT_ID, draftId)
                .putExtra(EXTRA_CHANGE_TARGET, targetId ?: 0L)

        fun createIntent(
            context: Context,
            itemId: Long,
            confirmInferred: Boolean = false,
            eventId: Long? = null,
            initialDraft: ItemEditViewModel.Draft? = null,
        ): Intent = Intent(context, ItemEditActivity::class.java).apply {
            putExtra(EXTRA_ITEM_ID, itemId)
            putExtra(EXTRA_CONFIRM_INFERRED, confirmInferred)
            if (itemId == 0L) {
                eventId?.let { putExtra(EXTRA_EVENT_ID, it) }
                initialDraft?.let { putExtra(EXTRA_INITIAL_DRAFT, it.toItemDraftBundle()) }
            }
        }
    }
}

/** DialogFragment restores an open picker when the editor Activity is recreated. */
class ItemEditPickerDialog : DialogFragment() {
    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
        val initial = Instant.ofEpochMilli(requireArguments().getLong("due")).atZone(ZoneId.systemDefault())
        return when (requireArguments().getInt("kind")) {
            DATE -> DatePickerDialog(requireContext(), { _, year, month, day ->
                (activity as? ItemEditActivity)?.pickDate(LocalDate.of(year, month + 1, day))
            }, initial.year, initial.monthValue - 1, initial.dayOfMonth)
            TIME -> TimePickerDialog(requireContext(), { _, hour, minute ->
                (activity as? ItemEditActivity)?.pickTime(LocalTime.of(hour, minute))
            }, initial.hour, initial.minute, DateFormat.is24HourFormat(requireContext()))
            REMINDER_DATE -> DatePickerDialog(requireContext(), { _, year, month, day ->
                (activity as? ItemEditActivity)?.pickReminderDate(LocalDate.of(year, month + 1, day))
            }, initial.year, initial.monthValue - 1, initial.dayOfMonth)
            REMINDER_TIME -> TimePickerDialog(requireContext(), { _, hour, minute ->
                (activity as? ItemEditActivity)?.pickReminderTime(LocalTime.of(hour, minute))
            }, initial.hour, initial.minute, DateFormat.is24HourFormat(requireContext()))
            else -> MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.item_edit_confirm_heading)
                .setItems(arrayOf(
                    getString(R.string.item_edit_today), getString(R.string.item_edit_tomorrow),
                    getString(R.string.item_edit_week), getString(R.string.item_edit_month),
                    getString(R.string.item_edit_six_months)
                )) { _, position ->
                    (activity as? ItemEditActivity)?.pickShortcut(ItemEditViewModel.Shortcut.entries[position])
                }
                .setNegativeButton(android.R.string.cancel, null)
                .create()
        }
    }

    companion object {
        internal const val DATE = 0
        internal const val TIME = 1
        internal const val SHORTCUT = 2
        internal const val REMINDER_DATE = 3
        internal const val REMINDER_TIME = 4
        internal fun create(kind: Int, due: Long?) = ItemEditPickerDialog().apply {
            arguments = Bundle().apply {
                putInt("kind", kind)
                putLong("due", due ?: System.currentTimeMillis())
            }
        }
    }
}
