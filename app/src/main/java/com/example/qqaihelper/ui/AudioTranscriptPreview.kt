package com.example.qqaihelper.ui

import android.content.Context
import android.text.InputType
import android.view.Gravity
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import androidx.annotation.StringRes
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.widget.AppCompatEditText
import androidx.core.widget.doAfterTextChanged
import com.example.qqaihelper.R
import com.google.android.material.dialog.MaterialAlertDialogBuilder

internal fun showAudioTranscriptPreview(
    context: Context,
    transcript: String,
    onConfirm: (String) -> Unit
): AlertDialog = showEditableTextPreview(context, R.string.audio_transcript_title, transcript, onConfirm)

internal fun showEditableTextPreview(
    context: Context,
    @StringRes title: Int,
    text: String,
    onConfirm: (String) -> Unit
): AlertDialog {
    val input = AppCompatEditText(context).apply {
        id = android.R.id.input
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
        gravity = Gravity.TOP or Gravity.START
        minLines = 3
        maxLines = 8
        setHint(title)
        setText(text)
    }
    val body = FrameLayout(context).apply {
        val inset = (24 * resources.displayMetrics.density).toInt()
        setPaddingRelative(inset, 0, inset, 0)
        addView(input, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
    }
    return MaterialAlertDialogBuilder(context)
        .setTitle(title)
        .setView(body)
        .setNegativeButton(android.R.string.cancel, null)
        .setPositiveButton(R.string.docx_preview_confirm) { _, _ ->
            input.text?.toString()?.takeUnless { it.isBlank() }?.let(onConfirm)
        }.show().also { dialog ->
            val confirm = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
            confirm.isEnabled = !input.text.isNullOrBlank()
            input.doAfterTextChanged { confirm.isEnabled = !it.isNullOrBlank() }
        }
}
