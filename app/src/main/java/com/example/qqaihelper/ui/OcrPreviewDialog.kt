package com.example.qqaihelper.ui

import android.content.Context
import androidx.appcompat.app.AlertDialog
import com.example.qqaihelper.R
import com.example.qqaihelper.tools.ConfirmedDocument
import com.example.qqaihelper.tools.OcrPreview

internal fun showOcrPreviewDialog(
    context: Context,
    preview: OcrPreview,
    onConfirm: (ConfirmedDocument) -> Unit
): AlertDialog = showEditableTextPreview(context, R.string.ocr_preview_title, preview.text) { edited ->
    preview.confirm(edited)?.let(onConfirm)
}.also { dialog ->
    dialog.setOnDismissListener { preview.close() }
}
