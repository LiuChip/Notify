package com.example.qqaihelper.ui

import android.app.Dialog
import android.os.Bundle
import android.text.InputFilter
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import androidx.appcompat.app.AlertDialog
import androidx.core.os.bundleOf
import androidx.core.widget.doAfterTextChanged
import androidx.fragment.app.DialogFragment
import com.example.qqaihelper.R
import com.example.qqaihelper.data.ConversationStore
import com.google.android.material.dialog.MaterialAlertDialogBuilder

class RenameChatDialog : DialogFragment() {
    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
        val args = requireArguments()
        val session = requireNotNull(args.getString(SESSION))
        // Material's default 80dp top and bottom insets can collapse the field above the IME.
        val inset = resources.getDimensionPixelSize(R.dimen.notify_space_lg)
        val builder = MaterialAlertDialogBuilder(requireContext())
            .setBackgroundInsetTop(inset)
            .setBackgroundInsetBottom(inset)
        val content = layoutInflater.inflate(R.layout.dialog_rename_chat, null)
        val input = content.findViewById<EditText>(R.id.chatRenameInput)
        input.filters = arrayOf(InputFilter.LengthFilter(ConversationStore.MANUAL_TITLE_LIMIT))
        input.setText(args.getString(TITLE))
        if (savedInstanceState == null) input.selectAll()
        val dialog = builder.setView(content)
            .setNegativeButton(R.string.dialog_cancel, null)
            .setPositiveButton(R.string.dialog_save) { _, _ ->
                ChatRuntime.viewModel(requireActivity()).renameConversation(session, input.text.toString().trim())
            }
            .create()
        dialog.setOnShowListener {
            val save = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
            save.isEnabled = input.text.isNotBlank()
            input.doAfterTextChanged { save.isEnabled = !it.isNullOrBlank() }
            input.setOnEditorActionListener { _, action, _ ->
                if (action != EditorInfo.IME_ACTION_DONE) return@setOnEditorActionListener false
                if (save.isEnabled) save.performClick()
                true
            }
            input.requestFocus()
        }
        // Keep the field at its natural height when a large keyboard leaves very little space.
        dialog.window?.setSoftInputMode(
            WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE or
                WindowManager.LayoutParams.SOFT_INPUT_ADJUST_PAN
        )
        return dialog
    }

    companion object {
        const val TAG = "rename_chat"
        private const val SESSION = "session"
        private const val TITLE = "title"

        fun create(session: String, title: String) = RenameChatDialog().apply {
            arguments = bundleOf(SESSION to session, TITLE to title)
        }
    }
}
