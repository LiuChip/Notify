package com.example.qqaihelper.tools

import android.content.Context
import android.content.DialogInterface
import android.view.LayoutInflater
import androidx.appcompat.app.AlertDialog
import androidx.core.widget.doAfterTextChanged
import com.example.qqaihelper.R
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.textfield.TextInputEditText

/** The dialog owns the preview until confirmation or dismissal. */
internal fun showDocxPreviewDialog(
    context: Context,
    session: DocumentPreviewSession,
    onConfirm: (ConfirmedDocument) -> Unit
): AlertDialog {
    val builder = MaterialAlertDialogBuilder(context)
    val content = LayoutInflater.from(builder.context).inflate(R.layout.dialog_docx_preview, null)
    val editor = content.findViewById<TextInputEditText>(R.id.docxPreviewText)
    editor.setText(session.markdown)
    val dialog = builder.setTitle(R.string.docx_preview_title)
        .setView(content)
        .setNegativeButton(android.R.string.cancel, null)
        .setPositiveButton(R.string.docx_preview_confirm, null)
        .create()
    dialog.setOnDismissListener { session.close() }
    dialog.show()
    val confirm = dialog.getButton(DialogInterface.BUTTON_POSITIVE)
    confirm.isEnabled = !editor.text.isNullOrBlank()
    editor.doAfterTextChanged { confirm.isEnabled = !it.isNullOrBlank() }
    confirm.setOnClickListener {
        val document = session.confirm(editor.text.toString()) ?: return@setOnClickListener
        dialog.dismiss()
        onConfirm(document)
    }
    return dialog
}
