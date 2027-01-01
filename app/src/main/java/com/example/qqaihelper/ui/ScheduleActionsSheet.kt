package com.example.qqaihelper.ui

import android.os.Bundle
import android.view.View
import android.widget.TextView
import androidx.core.os.bundleOf
import androidx.core.view.ViewCompat
import androidx.core.view.isVisible
import com.example.qqaihelper.R
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.bottomsheet.BottomSheetDialogFragment

class ScheduleActionsSheet : BottomSheetDialogFragment(R.layout.sheet_home_actions) {
    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        ViewCompat.setAccessibilityPaneTitle(view, getString(R.string.home_tools))
        view.findViewById<TextView>(R.id.todayAudit).text = requireArguments().getString("audit")
        val title = arguments?.getString("group")
        view.findViewById<TextView>(R.id.scheduleEditGroup).apply {
            isVisible = title != null
            if (title != null) text = getString(R.string.home_edit_group, title)
        }
        for (action in listOf(
            R.id.scheduleNewGroup, R.id.scheduleEditGroup, R.id.scheduleFullEdit,
            R.id.scheduleDrafts, R.id.scheduleReview, R.id.scheduleHistory,
            R.id.scheduleOrganize, R.id.scheduleSubtasks, R.id.scheduleUndoAi, R.id.scheduleArchives,
        )) {
            view.findViewById<View>(action).setOnClickListener {
                dismiss()
                parentFragmentManager.setFragmentResult(REQUEST, bundleOf(ACTION to action))
            }
        }
    }

    override fun onStart() {
        super.onStart()
        (dialog as? BottomSheetDialog)?.behavior?.state = BottomSheetBehavior.STATE_EXPANDED
    }

    companion object {
        const val REQUEST = "home_actions"
        const val ACTION = "action"
        fun create(group: String?, audit: String) = ScheduleActionsSheet().apply {
            arguments = bundleOf("group" to group, "audit" to audit)
        }
    }
}
