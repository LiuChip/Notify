package com.example.qqaihelper.ui

import android.os.Bundle
import android.view.View
import androidx.core.os.bundleOf
import androidx.core.view.ViewCompat
import com.example.qqaihelper.R
import com.google.android.material.bottomsheet.BottomSheetDialogFragment

class AttachmentSheet : BottomSheetDialogFragment(R.layout.sheet_attach) {
    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        ViewCompat.setAccessibilityHeading(view.findViewById(R.id.attachTitle), true)
        ViewCompat.setAccessibilityPaneTitle(view, getString(R.string.attach_title))
        for (id in listOf(R.id.attachFiles, R.id.attachInput, R.id.attachWorkspace, R.id.attachOrganize)) {
            view.findViewById<View>(id).setOnClickListener {
                dismiss()
                parentFragmentManager.setFragmentResult(REQUEST, bundleOf(ACTION to id))
            }
        }
    }

    companion object {
        const val REQUEST = "attachment_actions"
        const val ACTION = "action"
    }
}
