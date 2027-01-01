package com.example.qqaihelper.ui

import android.app.DatePickerDialog
import android.app.TimePickerDialog
import android.content.res.ColorStateList
import android.graphics.Color
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.ScrollView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import com.example.qqaihelper.BaseActivity
import androidx.lifecycle.lifecycleScope
import com.example.qqaihelper.HomeActivity
import com.example.qqaihelper.R
import com.example.qqaihelper.data.Item
import com.example.qqaihelper.data.ItemType
import com.example.qqaihelper.data.ScheduleTime
import com.example.qqaihelper.data.SubtaskRepository
import com.example.qqaihelper.data.inTransaction
import com.example.qqaihelper.reminder.ReminderRecurrence
import com.example.qqaihelper.reminder.ReminderScheduler
import com.example.qqaihelper.reminder.ReminderStore
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.button.MaterialButton
import com.google.android.material.checkbox.MaterialCheckBox
import com.google.android.material.color.MaterialColors
import com.google.android.material.progressindicator.LinearProgressIndicator
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/** Reviews title-only AI suggestions, sets user-owned times, and persists only confirmed steps. */
class SubtaskActivity : BaseActivity() {
    private val graph by lazy { HomeActivity.graphFor(this) }
    private val repository by lazy { SubtaskRepository(graph.helper) }
    private val scheduler by lazy { ReminderScheduler(this) }
    private val zone = ZoneId.systemDefault()
    private var parentId = 0L
    private var parent: Item? = null
    private var parentReminderSpecs = emptyList<ReminderStore.Spec>()
    private val pending = mutableListOf<PendingChild>()
    private var suggesting = false
    private var pendingEditorChild: Pair<Long, Int>? = null

    private val editChildLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val deletedId = result.data?.getLongExtra(ItemEditActivity.EXTRA_DELETED_ITEM_ID, 0L) ?: 0L
        val deletedChild = pendingEditorChild
        pendingEditorChild = null
        refreshChildren()
        if (result.resultCode == android.app.Activity.RESULT_OK && deletedId > 0L && deletedChild?.first == deletedId) {
            showChildUndo(deletedId, deletedChild.second)
        }
    }

    private data class PendingChild(
        var title: String,
        var inheritDeadline: Boolean,
        var customDeadline: Long? = null,
        var inheritReminders: Boolean = false,
        var customReminder: ReminderStore.Spec? = null,
        var recurrenceIndex: Int = 0,
    ) {
        fun deadline(parent: Item?): Long? =
            if (inheritDeadline) parent?.dueAt?.let(ScheduleTime::epoch) else customDeadline

        fun reminders(inherited: List<ReminderStore.Spec>): List<ReminderStore.Spec> =
            if (inheritReminders) inherited else listOfNotNull(customReminder)
    }

    private val childrenView get() = findViewById<LinearLayout>(R.id.subtasksChildren)
    private val proposalView get() = findViewById<LinearLayout>(R.id.subtasksProposalList)
    private val statusView get() = findViewById<TextView>(R.id.subtasksStatus)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        window.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        setContentView(R.layout.activity_subtasks)
        findViewById<MaterialToolbar>(R.id.subtasksToolbar).setNavigationOnClickListener {
            onBackPressedDispatcher.onBackPressed()
        }
        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.subtasksRoot)) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or
                WindowInsetsCompat.Type.displayCutout() or WindowInsetsCompat.Type.ime())
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
        title = getString(R.string.subtasks_title)
        parentId = savedInstanceState?.getLong(STATE_PARENT) ?: intent.getLongExtra(EXTRA_PARENT_ID, 0)
        if (savedInstanceState != null) {
            val childId = savedInstanceState.getLong(STATE_EDIT_CHILD_ID, 0L)
            if (childId > 0L) pendingEditorChild = childId to savedInstanceState.getInt(STATE_EDIT_CHILD_ORDER, 0)
        }
        if (savedInstanceState != null) pending.addAll(decodeDrafts(savedInstanceState.getString(STATE_DRAFTS).orEmpty()))
        findViewById<MaterialButton>(R.id.subtasksSuggest).setOnClickListener { suggest() }
        findViewById<MaterialButton>(R.id.subtasksAdd).setOnClickListener {
            if (pending.size < MAX_CHILDREN) {
                pending += PendingChild("", parent?.dueAt != null)
                renderProposal()
                showDraft(pending.lastIndex, edit = true)
            }
        }
        findViewById<MaterialButton>(R.id.subtasksConfirm).setOnClickListener { confirmProposal() }
        if (parentId > 0) loadParent() else chooseParent()
    }

    private fun showDraft(index: Int, edit: Boolean = false) {
        val row = proposalView.getChildAt(index) as? ViewGroup ?: return
        val field = row.getChildAt(0) as? EditText ?: return
        if (edit) field.requestFocus()
        val scroll = findViewById<ScrollView>(R.id.subtasksProposalScroll)
        scroll.post {
            if (!field.isAttachedToWindow) return@post
            scroll.smoothScrollTo(0, proposalView.top + row.top)
            if (edit && field.hasFocus()) {
                WindowCompat.getInsetsController(window, field).show(WindowInsetsCompat.Type.ime())
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putLong(STATE_PARENT, parentId)
        outState.putString(STATE_DRAFTS, encodeDrafts())
        pendingEditorChild?.let { (id, order) ->
            outState.putLong(STATE_EDIT_CHILD_ID, id)
            outState.putInt(STATE_EDIT_CHILD_ORDER, order)
        }
        super.onSaveInstanceState(outState)
    }

    override fun onResume() {
        super.onResume()
        if (parentId > 0) loadParent(renderProposal = false)
    }

    private fun chooseParent() {
        val candidates = repository.listParents()
        if (candidates.isEmpty()) {
            unavailable(R.string.subtasks_no_parent)
            findViewById<MaterialButton>(R.id.subtasksSuggest).isEnabled = false
            findViewById<MaterialButton>(R.id.subtasksAdd).isEnabled = false
            return
        }
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.subtasks_select_parent)
            .setItems(candidates.map { it.title }.toTypedArray()) { _, index ->
                parentId = candidates[index].id
                loadParent()
            }
            .setOnCancelListener { if (parentId == 0L) finish() }
            .show()
    }

    private fun unavailable(message: Int) {
        findViewById<View>(R.id.subtasksProposalScroll).isVisible = false
        findViewById<View>(R.id.subtasksActions).isVisible = false
        statusView.setBackgroundResource(R.drawable.notify_card_surface)
        statusView.setPadding(dp(16), dp(24), dp(16), dp(24))
        statusView.gravity = android.view.Gravity.CENTER
        status(getString(message))
    }

    private fun loadParent(renderProposal: Boolean = true) {
        val current = graph.items.get(parentId)?.takeIf {
            it.type == ItemType.TASK && it.parentId == null && it.deletedAt == null &&
                it.mergedInto == null && !it.done
        }
        if (current == null) {
            unavailable(R.string.subtasks_parent_missing)
            findViewById<MaterialButton>(R.id.subtasksSuggest).isEnabled = false
            findViewById<MaterialButton>(R.id.subtasksAdd).isEnabled = false
            findViewById<MaterialButton>(R.id.subtasksConfirm).isEnabled = false
            return
        }
        findViewById<View>(R.id.subtasksInfo).isVisible = true
        parent = current
        parentReminderSpecs = ReminderStore.list(graph.helper.readableDatabase, parentId)
            .filter { row ->
                row.explicit && row.status == "scheduled" &&
                    runCatching { ScheduleTime.epoch(row.triggerAt) > graph.clock.now() }.getOrDefault(false)
            }.map { ReminderStore.Spec(it.triggerAt, it.label, it.recurrenceRule, it.localTime) }
        findViewById<TextView>(R.id.subtasksParentTitle).text = current.title
        refreshChildren()
        if (renderProposal) renderProposal()
    }

    private fun refreshChildren() {
        val children = repository.list(parentId)
        val (total, complete) = repository.progress(parentId)
        findViewById<TextView>(R.id.subtasksProgress).apply {
            text = getString(R.string.subtasks_progress) + " $complete / $total"
            contentDescription = text
        }
        findViewById<LinearProgressIndicator>(R.id.subtasksProgressBar).apply {
            isVisible = total > 0
            max = maxOf(1, total)
            progress = complete
        }
        findViewById<View>(R.id.subtasksChildrenLabel).isVisible = children.isNotEmpty()
        childrenView.removeAllViews()
        children.forEachIndexed { index, child ->
            val row = stepCard()
            val header = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = android.view.Gravity.CENTER_VERTICAL
            }
            header.addView(TextView(this).apply {
                text = child.title
                textSize = 16f
                setTextColor(getColor(if (child.done) R.color.notify_muted else R.color.notify_ink))
                if (child.done) paintFlags = paintFlags or android.graphics.Paint.STRIKE_THRU_TEXT_FLAG
                minHeight = dp(48)
                gravity = android.view.Gravity.CENTER_VERTICAL
                isClickable = true
                isFocusable = true
                contentDescription = getString(R.string.subtasks_edit) + " " + (index + 1) + ": " + child.title
                setOnClickListener {
                    pendingEditorChild = child.id to index
                    editChildLauncher.launch(ItemEditActivity.createIntent(this@SubtaskActivity, child.id))
                }
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            header.addView(stepCheckbox().apply {
                text = getString(R.string.subtasks_done)
                contentDescription = "$text: ${child.title}"
                isChecked = child.done
                setOnCheckedChangeListener { _, done ->
                    graph.items.setDone(child.id, done, graph.clock.now())
                    scheduler.reconcile(child.id)
                    refreshChildren()
                }
            })
            row.addView(header)
            row.addView(stepActions().apply {
                addView(action(getString(R.string.subtasks_move_up), child.title, index > 0) {
                    reorderExisting(children, index, -1)
                })
                addView(action(getString(R.string.subtasks_move_down), child.title, index < children.lastIndex) {
                    reorderExisting(children, index, 1)
                })
                addView(action(getString(R.string.subtasks_delete), child.title, true) {
                    deleteChild(child.id, index)
                })
            })
            childrenView.addView(row)
        }
    }

    private fun reorderExisting(children: List<Item>, index: Int, delta: Int) {
        val target = index + delta
        if (target !in children.indices) return
        val ids = children.map(Item::id).toMutableList()
        ids.add(target, ids.removeAt(index))
        if (repository.reorder(parentId, ids, graph.clock.now())) refreshChildren()
    }

    private fun deleteChild(childId: Long, oldOrder: Int) {
        val child = graph.items.get(childId) ?: return
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.subtasks_delete)
            .setMessage(child.title)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                if (repository.delete(parentId, childId, graph.clock.now())) {
                    scheduler.reconcile(childId)
                    refreshChildren()
                    showChildUndo(childId, oldOrder)
                }
            }.show()
    }

    private fun showChildUndo(childId: Long, oldOrder: Int) {
        Snackbar.make(findViewById(R.id.subtasksRoot), R.string.subtasks_deleted, Snackbar.LENGTH_LONG)
            .setAction(R.string.subtasks_restore) {
                if (restoreChild(childId, oldOrder)) {
                    val synced = runCatching { scheduler.reconcile(childId) }.isSuccess
                    refreshChildren()
                    status(getString(if (synced) R.string.subtasks_restored else R.string.recycle_bin_restore_reminder_pending))
                } else status(getString(R.string.subtasks_undo_failed))
            }.show()
    }

    private fun restoreChild(childId: Long, oldOrder: Int): Boolean {
        return try {
            graph.helper.writableDatabase.inTransaction {
                val currentParent = graph.items.get(parentId) ?: return@inTransaction false
                val currentChild = graph.items.get(childId) ?: return@inTransaction false
                if (currentParent.type != ItemType.TASK || currentParent.parentId != null ||
                    currentParent.done || currentParent.deletedAt != null || currentParent.mergedInto != null ||
                    currentChild.parentId != parentId || currentChild.deletedAt == null || currentChild.mergedInto != null
                ) return@inTransaction false
                // Read siblings while the deleted child is still excluded.
                val ordered = repository.list(parentId).map(Item::id).toMutableList()
                ordered.add(oldOrder.coerceIn(0, ordered.size), childId)
                val now = graph.clock.now()
                if (!graph.items.restore(childId, now)) return@inTransaction false
                check(repository.reorder(parentId, ordered, now))
                true
            }
        } catch (_: IllegalStateException) {
            false
        }
    }

    private fun suggest() {
        val current = parent ?: return
        if (suggesting) return
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.subtasks_suggest)
            .setMessage(R.string.subtasks_ai_disclosure)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(android.R.string.ok) { _, _ -> requestSuggestion(current) }
            .show()
    }

    private fun requestSuggestion(current: Item) {
        suggesting = true
        findViewById<MaterialButton>(R.id.subtasksSuggest).isEnabled = false
        status(getString(R.string.subtasks_ai_loading))
        lifecycleScope.launch {
            val response = try {
                withContext(Dispatchers.IO) {
                    graph.trackedModelClient("subtask_decomposition").complete(
                        "根据复杂待办拟定 2 到 12 个简短、可执行的子任务。仅返回 JSON 字符串数组，例如 [\"准备材料\",\"填写\"]。不得输出日期、时间、提醒、其他字段或代码围栏。",
                        buildString {
                            append("父任务：").append(current.title)
                            current.content?.takeIf(String::isNotBlank)?.let { append("\n补充信息：").append(it.take(2_000)) }
                        },
                        90_000L,
                    )
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            }
            suggesting = false
            findViewById<MaterialButton>(R.id.subtasksSuggest).isEnabled = true
            if (response == null) {
                status(getString(R.string.subtasks_ai_failed))
                return@launch
            }
            try {
                val titles = SubtaskProposalParser.parse(response)
                if (repository.list(current.id).size + pending.size + titles.size > MAX_CHILDREN) {
                    status(getString(R.string.subtasks_ai_empty))
                    return@launch
                }
                val firstNew = pending.size
                pending.addAll(titles.map {
                    PendingChild(it, current.dueAt != null)
                })
                status("")
                renderProposal()
                showDraft(firstNew)
            } catch (_: Exception) {
                status(getString(R.string.subtasks_ai_empty))
            }
        }
    }

    private fun renderProposal() {
        findViewById<View>(R.id.subtasksProposalLabel).isVisible = pending.isNotEmpty()
        proposalView.removeAllViews()
        pending.forEachIndexed { index, draft ->
            val card = stepCard()
            card.addView(EditText(this).apply {
                hint = getString(R.string.item_edit_title)
                textSize = 16f
                minHeight = dp(48)
                setTextColor(getColor(R.color.notify_ink))
                setHintTextColor(getColor(R.color.notify_muted))
                backgroundTintList = ColorStateList.valueOf(getColor(R.color.notify_action))
                imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_DONE
                setSingleLine(true)
                setText(draft.title)
                contentDescription = getString(R.string.subtasks_proposal) + " " + (index + 1)
                addTextChangedListener(object : TextWatcher {
                    override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                    override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                        draft.title = s?.toString().orEmpty()
                    }
                    override fun afterTextChanged(s: Editable?) = Unit
                })
            })
            val summary = TextView(this).apply {
                text = describeTimes(draft)
                textSize = 14f
                setTextColor(getColor(R.color.notify_muted))
                setPadding(dp(4), dp(6), dp(4), dp(8))
                accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            }
            card.addView(summary)
            card.addView(stepCheckbox().apply {
                text = getString(R.string.subtasks_inherit_deadline)
                isChecked = draft.inheritDeadline
                isEnabled = this@SubtaskActivity.parent?.dueAt != null
                setOnCheckedChangeListener { _, checked ->
                    draft.inheritDeadline = checked
                    summary.text = describeTimes(draft)
                }
            })
            card.addView(action(getString(R.string.subtasks_set_deadline), getString(R.string.subtasks_set_deadline), true) {
                pickDateTime(draft.deadline(parent) ?: graph.clock.now() + DAY_MILLIS) { millis ->
                    draft.inheritDeadline = false
                    draft.customDeadline = millis
                    renderProposal()
                }
            })
            if (draft.customDeadline != null) {
                card.addView(action(getString(R.string.subtasks_remove_deadline), draft.title, true) {
                    draft.customDeadline = null
                    draft.inheritDeadline = false
                    renderProposal()
                })
            }
            card.addView(stepCheckbox().apply {
                text = getString(R.string.subtasks_inherit_reminders)
                isChecked = draft.inheritReminders
                isEnabled = parentReminderSpecs.isNotEmpty()
                setOnCheckedChangeListener { _, checked ->
                    draft.inheritReminders = checked
                    summary.text = describeTimes(draft)
                }
            })
            card.addView(action(getString(R.string.subtasks_set_reminder), getString(R.string.subtasks_set_reminder), true) {
                chooseRecurrence(draft)
            })
            if (draft.customReminder != null) {
                card.addView(action(getString(R.string.subtasks_remove_reminder), draft.title, true) {
                    draft.customReminder = null
                    draft.inheritReminders = false
                    renderProposal()
                })
            }
            val ordering = stepActions()
            ordering.addView(action(getString(R.string.subtasks_move_up), draft.title, index > 0) {
                pending.add(index - 1, pending.removeAt(index))
                renderProposal()
            })
            ordering.addView(action(getString(R.string.subtasks_move_down), draft.title, index < pending.lastIndex) {
                pending.add(index + 1, pending.removeAt(index))
                renderProposal()
            })
            ordering.addView(action(getString(R.string.subtasks_delete), draft.title, true) {
                pending.removeAt(index)
                renderProposal()
            })
            card.addView(ordering)
            proposalView.addView(card)
        }
        findViewById<MaterialButton>(R.id.subtasksConfirm).isEnabled = pending.isNotEmpty()
    }

    private fun describeTimes(draft: PendingChild): String {
        fun format(millis: Long): String =
            java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.MEDIUM, java.text.DateFormat.SHORT)
                .format(java.util.Date(millis))
        val deadline = draft.deadline(parent)?.let(::format) ?: getString(R.string.subtasks_no_time)
        val reminders = draft.reminders(parentReminderSpecs).joinToString(", ") { spec ->
            val recurrence = when (spec.recurrenceRule?.substringBefore(';')) {
                "FREQ=DAILY" -> R.string.subtasks_daily
                "FREQ=WEEKLY" -> R.string.subtasks_weekly
                "FREQ=MONTHLY" -> R.string.subtasks_monthly
                else -> R.string.subtasks_once
            }
            format(ScheduleTime.epoch(spec.triggerAt)) + " (" + getString(recurrence) + ")"
        }.ifEmpty { getString(R.string.subtasks_no_reminders) }
        return getString(R.string.subtasks_parent_time) + ": " + deadline + "\n" +
            getString(R.string.subtasks_parent_reminders) + ": " + reminders
    }

    private fun chooseRecurrence(draft: PendingChild) {
        val choices = listOf(R.string.subtasks_once, R.string.subtasks_daily, R.string.subtasks_weekly, R.string.subtasks_monthly)
            .map(::getString).toTypedArray()
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.subtasks_set_reminder)
            .setSingleChoiceItems(choices, draft.recurrenceIndex) { dialog, index ->
                draft.recurrenceIndex = index
                dialog.dismiss()
                val initial = draft.customReminder?.let { ScheduleTime.epoch(it.triggerAt) } ?: graph.clock.now() + HOUR_MILLIS
                pickDateTime(initial) { millis ->
                    val local = Instant.ofEpochMilli(millis).atZone(zone)
                    val rule = when (draft.recurrenceIndex) {
                        1 -> "FREQ=DAILY"
                        2 -> ReminderRecurrence.weeklyRule(local.toLocalDate())
                        3 -> ReminderRecurrence.monthlyRule(local.toLocalDate())
                        else -> null
                    }
                    draft.inheritReminders = false
                    draft.customReminder = ReminderStore.Spec(
                        ScheduleTime.iso(millis), recurrenceRule = rule,
                        localTime = rule?.let { local.toLocalTime().toString() },
                    )
                    renderProposal()
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun confirmProposal() {
        val current = parent ?: return
        if (pending.isEmpty()) return
        if (pending.size + repository.list(parentId).size > MAX_CHILDREN) {
            status(getString(R.string.subtasks_ai_empty))
            return
        }
        val now = graph.clock.now()
        val drafts = mutableListOf<SubtaskRepository.NewChild>()
        for ((index, proposal) in pending.withIndex()) {
            val title = proposal.title.trim()
            if (!SubtaskProposalParser.isValidTitle(title)) {
                showDraft(index, edit = true)
                status(getString(R.string.subtasks_invalid_title))
                return
            }
            val due = proposal.deadline(current)
            val reminders = proposal.reminders(parentReminderSpecs)
            if ((due != null && due <= now) || reminders.any {
                    runCatching { ScheduleTime.epoch(it.triggerAt) <= now }.getOrDefault(true)
                }) {
                showDraft(index)
                status(getString(R.string.subtasks_invalid_time))
                return
            }
            if (due == null && reminders.isEmpty()) {
                showDraft(index)
                status(getString(R.string.subtasks_missing_reminder))
                return
            }
            drafts += SubtaskRepository.NewChild(title, due, reminders)
        }
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.subtasks_confirm)
            .setMessage(getString(R.string.subtasks_confirm_message) + "\n\n" +
                pending.joinToString("\n\n") { it.title.trim() + "\n" + describeTimes(it) })
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                val created = try {
                    repository.createChildren(parentId, drafts, graph.clock.now())
                } catch (_: Exception) {
                    null
                }
                if (created == null) status(getString(R.string.subtasks_stale)) else {
                    pending.clear()
                    created.forEach(scheduler::reconcile)
                    refreshChildren()
                    renderProposal()
                    status(getString(R.string.subtasks_created, created.size))
                }
            }
            .show()
    }

    private fun pickDateTime(initial: Long, result: (Long) -> Unit) {
        val local = Instant.ofEpochMilli(initial).atZone(zone)
        DatePickerDialog(
            this,
            { _, year, month, day ->
                val date = LocalDate.of(year, month + 1, day)
                TimePickerDialog(
                    this,
                    { _, hour, minute ->
                        val localDateTime = date.atTime(hour, minute)
                        val offset = zone.rules.getValidOffsets(localDateTime).singleOrNull()
                        if (offset == null) status(getString(R.string.subtasks_invalid_time))
                        else result(localDateTime.toInstant(offset).toEpochMilli())
                    },
                    local.hour, local.minute, android.text.format.DateFormat.is24HourFormat(this),
                ).show()
            },
            local.year, local.monthValue - 1, local.dayOfMonth,
        ).show()
    }

    private fun stepCard() = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setBackgroundResource(R.drawable.notify_card_surface)
        setPadding(dp(16), dp(12), dp(16), dp(8))
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(12) }
    }

    private fun stepCheckbox() = MaterialCheckBox(this).apply {
        minHeight = dp(48)
        textSize = 14f
        setTextColor(getColor(R.color.notify_ink))
    }

    private val stackActions: Boolean get() {
        val config = resources.configuration
        return config.fontScale > 1.25f || config.screenWidthDp < 340 ||
            (config.locales[0].language != "zh" && config.screenWidthDp < 460)
    }

    private fun stepActions() = LinearLayout(this).apply {
        orientation = if (stackActions) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
        setPadding(0, dp(4), 0, 0)
    }

    private fun action(label: String, subject: String, enabled: Boolean, click: () -> Unit) =
        MaterialButton(this).apply {
            text = label
            isEnabled = enabled
            minHeight = dp(48)
            minWidth = 0
            textSize = 14f
            setPadding(dp(4), dp(8), dp(4), dp(8))
            backgroundTintList = ColorStateList.valueOf(Color.TRANSPARENT)
            val deletion = label == getString(R.string.subtasks_delete)
            val ordering = deletion || label == getString(R.string.subtasks_move_up) ||
                label == getString(R.string.subtasks_move_down)
            if (ordering && !stackActions) layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
            setTextColor(when {
                !enabled -> getColor(R.color.notify_muted)
                deletion -> MaterialColors.getColor(this, androidx.appcompat.R.attr.colorError)
                else -> getColor(R.color.notify_action)
            })
            contentDescription = if (subject.isBlank() || label == subject) label else "$label: $subject"
            setOnClickListener { click() }
        }

    private fun status(message: String) {
        statusView.text = message
        statusView.visibility = if (message.isBlank()) View.GONE else View.VISIBLE
    }

    private fun encodeDrafts() = JSONArray().apply {
        pending.forEach { draft ->
            val custom = draft.customReminder?.let {
                JSONObject().put("triggerAt", it.triggerAt).put("label", it.label ?: JSONObject.NULL)
                    .put("recurrenceRule", it.recurrenceRule ?: JSONObject.NULL)
                    .put("localTime", it.localTime ?: JSONObject.NULL)
            } ?: JSONObject.NULL
            put(JSONObject().put("title", draft.title).put("inheritDeadline", draft.inheritDeadline)
                .put("customDeadline", draft.customDeadline ?: JSONObject.NULL)
                .put("inheritReminders", draft.inheritReminders)
                .put("recurrenceIndex", draft.recurrenceIndex).put("customReminder", custom))
        }
    }.toString()

    private fun decodeDrafts(raw: String): List<PendingChild> {
        return try {
            val json = JSONArray(raw)
            if (json.length() > MAX_CHILDREN) emptyList() else (0 until json.length()).map { index ->
            val item = json.getJSONObject(index)
            val custom = item.optJSONObject("customReminder")?.let {
                ReminderStore.Spec(it.getString("triggerAt"), it.optNullable("label"),
                    it.optNullable("recurrenceRule"), it.optNullable("localTime"))
            }
            PendingChild(
                item.optString("title").take(80), item.optBoolean("inheritDeadline"),
                item.opt("customDeadline").takeUnless { it == null || it === JSONObject.NULL }?.let { (it as Number).toLong() },
                item.optBoolean("inheritReminders"), custom, item.optInt("recurrenceIndex").coerceIn(0, 3),
            )
        }
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun JSONObject.optNullable(key: String) = optString(key).takeUnless { it == "null" || it.isBlank() }
    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()

    companion object {
        const val EXTRA_PARENT_ID = "parentId"
        private const val STATE_PARENT = "stateParent"
        private const val STATE_DRAFTS = "stateDrafts"
        private const val STATE_EDIT_CHILD_ID = "stateEditChildId"
        private const val STATE_EDIT_CHILD_ORDER = "stateEditChildOrder"
        private const val MAX_CHILDREN = 20
        private const val DAY_MILLIS = 24 * 60 * 60 * 1_000L
        private const val HOUR_MILLIS = 60 * 60 * 1_000L
    }
}
