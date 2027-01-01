package com.example.qqaihelper.ui

import android.os.Bundle
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import androidx.core.os.bundleOf
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import androidx.core.widget.NestedScrollView
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentManager
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.example.qqaihelper.R
import com.example.qqaihelper.agent.ChangeOperation
import com.example.qqaihelper.ui.OrganizeViewModel.Notice
import com.example.qqaihelper.ui.OrganizeViewModel.Stage
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.bottomsheet.BottomSheetDialogFragment
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

/** Back and swipe minimize pending work. Only explicit actions commit or discard it. */
internal class OrganizeDialogFragment : BottomSheetDialogFragment(R.layout.sheet_organize) {
    private val vm by lazy { OrganizeViewModel.shared(requireActivity()) }

    override fun onStart() {
        super.onStart()
        (dialog as? BottomSheetDialog)?.behavior?.apply {
            maxHeight = (resources.displayMetrics.heightPixels * .9f).toInt()
            skipCollapsed = true
            state = BottomSheetBehavior.STATE_EXPANDED
        }
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val header = view.findViewById<TextView>(R.id.organizeHeader)
        val status = view.findViewById<TextView>(R.id.organizeStatus)
        val hint = view.findViewById<TextView>(R.id.organizeHint)
        val prompt = view.findViewById<EditText>(R.id.organizeRequest)
        val primary = view.findViewById<Button>(R.id.organizePrimary)
        val secondary = view.findViewById<Button>(R.id.organizeSecondary)
        val undo = view.findViewById<Button>(R.id.organizeUndo)
        val progress = view.findViewById<View>(R.id.organizeProgress)
        val scroll = view.findViewById<NestedScrollView>(R.id.organizeScroll)
        val changes = view.findViewById<android.widget.LinearLayout>(R.id.organizeChanges)
        val rows = OrganizeRows(changes, vm::toggle)
        val session = arguments?.getString(SESSION)
        val choice = session?.let { ConversationModels(requireContext()).resolve(it) }
        ViewCompat.setAccessibilityHeading(header, true)
        ViewCompat.setAccessibilityPaneTitle(view, getString(R.string.organize_title))
        vm.loadUndo()
        prompt.doAfterTextChanged {
            if (vm.state.value.stage == Stage.READY) primary.isEnabled = !it.isNullOrBlank()
        }
        primary.setOnClickListener {
            if (vm.state.value.complete) {
                dismiss()
                return@setOnClickListener
            }
            when (vm.state.value.stage) {
                Stage.READY -> {
                    prompt.clearFocus()
                    ViewCompat.getWindowInsetsController(view)?.hide(WindowInsetsCompat.Type.ime())
                    vm.propose(prompt.text.toString().trim(), choice)
                }
                Stage.PROPOSING -> dismiss()
                Stage.REVIEW -> vm.confirm()
                Stage.WORKING -> Unit
            }
        }
        secondary.setOnClickListener {
            when (vm.state.value.stage) {
                Stage.READY -> dismiss()
                Stage.PROPOSING, Stage.REVIEW -> {
                    vm.abandon()
                    dismiss()
                }
                Stage.WORKING -> Unit
            }
        }
        undo.setOnClickListener { vm.undo() }
        var previous: Stage? = null
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    vm.state.collect { state ->
                        val stage = state.stage
                        val ready = stage == Stage.READY
                        val review = stage == Stage.REVIEW
                        val working = stage == Stage.WORKING
                        val proposing = stage == Stage.PROPOSING
                        val blocked = state.selected.any(state.conflicts::contains)
                        isCancelable = !working
                        (dialog as? BottomSheetDialog)?.behavior?.isDraggable = !working
                        if (previous != stage) scroll.scrollTo(0, 0)
                        previous = stage
                        header.setText(if (review) R.string.organize_suggestions else R.string.organize_title)
                        prompt.isVisible = ready && !state.complete
                        undo.isVisible = ready && state.undoId != null
                        changes.isVisible = review
                        progress.isVisible = proposing || working
                        status.text = when (stage) {
                            Stage.READY -> getString(state.notice.message())
                            Stage.PROPOSING -> getString(R.string.organize_progress, state.count ?: 0, state.round)
                            Stage.REVIEW -> getString(R.string.organize_total, state.selected.size, state.review?.indices?.size ?: 0)
                            Stage.WORKING -> getString(R.string.organize_working)
                        }
                        hint.isVisible = !working && !state.complete && (!review || blocked)
                        hint.setTextColor(requireContext().getColor(if (blocked) R.color.notify_overdue else R.color.notify_muted))
                        hint.text = when {
                            review -> getString(R.string.organize_resolve)
                            proposing -> getString(R.string.organize_later)
                            else -> listOfNotNull(choice?.label?.takeIf(String::isNotBlank)?.let {
                                getString(R.string.organize_model, it)
                            }, getString(R.string.organize_private)).joinToString("\n")
                        }
                        rows.render(state)
                        secondary.setText(when (stage) {
                            Stage.PROPOSING -> R.string.organize_stop
                            Stage.REVIEW -> R.string.organize_discard
                            else -> R.string.organize_quit
                        })
                        secondary.isVisible = !working && !state.complete
                        primary.isVisible = !working
                        primary.isEnabled = proposing || state.complete || ready && prompt.text.isNotBlank() || state.canApply
                        primary.text = when (stage) {
                            Stage.READY -> getString(if (state.complete) R.string.organize_done else R.string.organize_propose)
                            Stage.PROPOSING -> getString(R.string.organize_collapse)
                            Stage.REVIEW -> {
                                val moves = state.review?.let { data ->
                                    data.indices.all { data.operations[it - 1] is ChangeOperation.Attach }
                                } == true
                                val count = state.selected.size
                                resources.getQuantityString(if (moves) R.plurals.organize_move_count
                                    else R.plurals.organize_selected_count, count, count)
                            }
                            Stage.WORKING -> ""
                        }
                    }
                }
                launch {
                    vm.state.collectLatest { state ->
                        if (state.stage == Stage.REVIEW) {
                            while (true) {
                                vm.refreshConflicts()
                                delay(1500)
                            }
                        }
                    }
                }
            }
        }
    }

    override fun onDismiss(dialog: android.content.DialogInterface) {
        if (isAdded && activity?.isChangingConfigurations == false) vm.acknowledge()
        super.onDismiss(dialog)
    }

    companion object {
        private const val SESSION = "organizer_session"
        const val TAG = "organizeCalendar"
        fun show(manager: FragmentManager, session: String? = null) {
            if (manager.isStateSaved || manager.findFragmentByTag(TAG) != null) return
            OrganizeDialogFragment().apply { arguments = bundleOf(SESSION to session) }.show(manager, TAG)
        }
    }
}

private fun Notice.message() = when (this) {
    Notice.EMPTY -> R.string.organize_empty
    Notice.NO_PROGRESS -> R.string.organize_no_progress
    Notice.TIMEOUT -> R.string.organize_timeout
    Notice.FAILED -> R.string.organize_failed
    Notice.APPLIED -> R.string.organize_applied
    Notice.UNDONE -> R.string.organize_undone
    Notice.STALE -> R.string.organize_stale
    Notice.CHANGING -> R.string.organize_busy
    Notice.NONE -> R.string.organize_start_desc
}

internal fun Fragment.bindOrganizer(view: View, onSaved: () -> Unit = {}) {
    val vm = OrganizeViewModel.shared(requireActivity())
    val button = view.findViewById<Button>(R.id.organizePending)
    button.setOnClickListener { OrganizeDialogFragment.show(childFragmentManager) }
    var revision = vm.state.value.revision
    viewLifecycleOwner.lifecycleScope.launch {
        viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
            vm.state.collect { state ->
                if (revision != state.revision) {
                    revision = state.revision
                    onSaved()
                }
                button.isVisible = state.stage == Stage.REVIEW || state.stage == Stage.PROPOSING ||
                    state.stage == Stage.READY && state.notice != Notice.NONE
                if (button.isVisible) button.setText(when (state.stage) {
                    Stage.REVIEW -> R.string.organize_resume
                    Stage.PROPOSING -> R.string.organize_wait
                    else -> R.string.organize_result
                })
            }
        }
    }
}
