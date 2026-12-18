package com.example.qqaihelper.tools

import android.content.Context
import android.content.DialogInterface
import android.view.LayoutInflater
import android.widget.Button
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import com.example.qqaihelper.R
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.textfield.TextInputEditText

/** Reviews extracted pages locally and returns a snapshot independent of the staging files. */
internal fun showPdfPreviewDialog(
    context: Context,
    session: DocumentPreviewSession,
    onConfirm: (ConfirmedPdfPreview) -> Unit
): AlertDialog {
    require(session.pdfPages.isNotEmpty())
    val builder = MaterialAlertDialogBuilder(context)
    val content = LayoutInflater.from(builder.context).inflate(R.layout.dialog_pdf_preview, null)
    val editor = content.findViewById<TextInputEditText>(R.id.pdfPreviewText)
    val indicator = content.findViewById<TextView>(R.id.pdfPreviewPosition)
    val previous = content.findViewById<Button>(R.id.pdfPreviewPrevious)
    val next = content.findViewById<Button>(R.id.pdfPreviewNext)
    var position = 0

    fun savePage() {
        session.editPdfPage(position, editor.text.toString())
    }

    fun showPage() {
        val page = session.pdfPages[position]
        indicator.text = context.getString(
            R.string.pdf_preview_position, page.pageNumber, session.pdfPages.size, page.chunkIndex, session.pdfChunkCount
        )
        editor.setText(page.text)
        editor.scrollTo(0, 0)
        previous.isEnabled = position > 0
        next.isEnabled = position < session.pdfPages.lastIndex
    }

    fun moveTo(target: Int) {
        if (target !in session.pdfPages.indices) return
        savePage()
        position = target
        showPage()
    }

    showPage()
    previous.setOnClickListener { moveTo(position - 1) }
    next.setOnClickListener { moveTo(position + 1) }
    val dialog = builder.setTitle(R.string.pdf_preview_title)
        .setView(content)
        .setNegativeButton(android.R.string.cancel, null)
        .setPositiveButton(R.string.pdf_preview_confirm, null)
        .create()
    dialog.setOnDismissListener { session.close() }
    dialog.setOnShowListener {
        dialog.getButton(DialogInterface.BUTTON_POSITIVE).setOnClickListener {
            savePage()
            if (session.pdfPages.all { it.text.isBlank() }) {
                editor.error = context.getString(R.string.pdf_preview_empty)
                return@setOnClickListener
            }
            val confirmed = session.confirmPdf() ?: return@setOnClickListener
            onConfirm(confirmed)
            dialog.dismiss()
        }
    }
    dialog.show()
    return dialog
}
