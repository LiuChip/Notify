package com.example.qqaihelper.ui

import android.app.Dialog
import android.os.Bundle
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.core.widget.doAfterTextChanged
import androidx.fragment.app.DialogFragment
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.Lifecycle
import com.example.qqaihelper.HomeActivity
import com.example.qqaihelper.R
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.launch

/** Progress → review diff → explicit confirm; cancellation only discards staged work. */
internal class OrganizeDialogFragment : DialogFragment() {
    private lateinit var vm: OrganizeViewModel
    private lateinit var prompt: EditText
    private lateinit var progress: ProgressBar
    private lateinit var status: TextView
    private lateinit var review: TextView
    private lateinit var startButton: android.widget.Button
    private lateinit var confirmButton: android.widget.Button
    private var exitHandled = false

    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
        val graph = HomeActivity.graphFor(requireContext().applicationContext)
        vm = ViewModelProvider(this, object : ViewModelProvider.Factory {
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                @Suppress("UNCHECKED_CAST")
                return OrganizeViewModel(graph.organizer) as T
            }
        })[OrganizeViewModel::class.java]
        val content = LinearLayout(requireContext()).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 16, 48, 0)
        }
        prompt = EditText(requireContext()).apply {
            hint = getString(R.string.organize_prompt_hint)
            minLines = 2
        }
        progress = ProgressBar(requireContext()).apply { isIndeterminate = true; visibility = android.view.View.GONE }
        status = TextView(requireContext())
        review = TextView(requireContext())
        content.addView(prompt)
        content.addView(progress)
        content.addView(status)
        content.addView(review)
        val dialog = MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.organize_title)
            .setView(content)
            .setNegativeButton(R.string.dialog_cancel, null)
            .setNeutralButton(R.string.organize_undo, null)
            .setPositiveButton(R.string.organize_propose, null)
            .create()
        dialog.setCancelable(true)
        dialog.setCanceledOnTouchOutside(true)
        dialog.setOnShowListener {
            startButton = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
            confirmButton = dialog.getButton(AlertDialog.BUTTON_NEGATIVE)
            dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener { vm.undo() }
            startButton.setOnClickListener { vm.propose(prompt.text?.toString().orEmpty()) }
            confirmButton.setOnClickListener { vm.confirm() }
            confirmButton.visibility = android.view.View.GONE
            prompt.doAfterTextChanged {
                startButton.isEnabled = vm.state.value.stage == OrganizeViewModel.Stage.READY && !it.isNullOrBlank()
            }
            render(vm.state.value)
        }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.RESUMED) {
                vm.state.collect(::render)
            }
        }
        return dialog
    }

    private fun render(state: OrganizeViewModel.State) {
        if (!::startButton.isInitialized) return
        updateDismissalPolicy(state.stage)
        progress.visibility = if (state.stage == OrganizeViewModel.Stage.PROPOSING || state.stage == OrganizeViewModel.Stage.WORKING) android.view.View.VISIBLE else android.view.View.GONE
        prompt.isEnabled = state.stage == OrganizeViewModel.Stage.READY
        startButton.isEnabled = state.stage == OrganizeViewModel.Stage.READY && prompt.text?.isNotBlank() == true
        startButton.visibility = if (state.stage == OrganizeViewModel.Stage.REVIEW) android.view.View.GONE else android.view.View.VISIBLE
        confirmButton.visibility = if (state.stage == OrganizeViewModel.Stage.REVIEW) android.view.View.VISIBLE else android.view.View.GONE
        confirmButton.isEnabled = state.stage == OrganizeViewModel.Stage.REVIEW
        val undo = (dialog as? AlertDialog)?.getButton(AlertDialog.BUTTON_NEUTRAL)
        undo?.isEnabled = state.stage == OrganizeViewModel.Stage.READY && state.undoId != null
        status.text = when (state.stage) {
            OrganizeViewModel.Stage.READY -> getString(when (state.notice) {
                OrganizeViewModel.Notice.EMPTY -> R.string.organize_empty
                OrganizeViewModel.Notice.NO_PROGRESS -> R.string.organize_no_progress
                OrganizeViewModel.Notice.TIMEOUT -> R.string.organize_timeout
                OrganizeViewModel.Notice.FAILED -> R.string.organize_failed
                OrganizeViewModel.Notice.APPLIED -> R.string.organize_applied
                OrganizeViewModel.Notice.UNDONE -> R.string.organize_undone
                OrganizeViewModel.Notice.STALE -> R.string.organize_stale
                else -> R.string.organize_enter_prompt
            })
            OrganizeViewModel.Stage.PROPOSING -> getString(R.string.organize_progress, state.count ?: 0, state.round)
            OrganizeViewModel.Stage.REVIEW -> getString(R.string.organize_review_prompt)
            OrganizeViewModel.Stage.WORKING -> getString(R.string.organize_working)
        }
        review.text = state.review?.changes?.joinToString("\n") { "${it.index}. ${it.description}" }.orEmpty()
        confirmButton.setText(R.string.organize_confirm)
    }

    /** Keep explicit apply/undo visible while running; dismissal would otherwise clear its ViewModel. */
    private fun updateDismissalPolicy(stage: OrganizeViewModel.Stage) {
        val allowDismiss = stage != OrganizeViewModel.Stage.WORKING
        isCancelable = allowDismiss
        (dialog as? AlertDialog)?.let {
            it.setCancelable(allowDismiss)
            it.setCanceledOnTouchOutside(allowDismiss)
        }
    }

    override fun onCancel(dialog: android.content.DialogInterface) {
        super.onCancel(dialog)
        abandonOnce()
    }

    // DialogFragment also dismisses its window during recreation. Explicit cancellation
    // is handled above, and permanent removal is handled by the ViewModel's onCleared.
    private fun abandonOnce() {
        if (!exitHandled && ::vm.isInitialized) {
            exitHandled = true
            vm.abandon()
        }
    }

    companion object {
        const val TAG = "organizeCalendar"
        fun show(manager: androidx.fragment.app.FragmentManager) {
            if (manager.isStateSaved || manager.findFragmentByTag(TAG) != null) return
            OrganizeDialogFragment().show(manager, TAG)
        }
    }
}
