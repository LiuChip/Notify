package com.example.qqaihelper.ui

import android.content.Context
import androidx.appcompat.app.AlertDialog
import com.example.qqaihelper.R
import com.google.android.material.dialog.MaterialAlertDialogBuilder

internal fun showAudioUploadConsent(
    context: Context,
    host: String,
    onDismiss: () -> Unit = {},
    onConfirm: () -> Unit
): AlertDialog =
    MaterialAlertDialogBuilder(context)
        .setTitle(R.string.audio_upload_title)
        .setMessage(context.getString(R.string.audio_upload_message, host))
        .setNegativeButton(android.R.string.cancel, null)
        .setPositiveButton(R.string.audio_upload_confirm) { _, _ -> onConfirm() }
        .show().also { dialog -> dialog.setOnDismissListener { onDismiss() } }
