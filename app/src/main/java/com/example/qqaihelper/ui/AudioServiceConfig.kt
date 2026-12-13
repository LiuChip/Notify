package com.example.qqaihelper.ui

import android.content.Context
import android.text.InputType
import android.widget.LinearLayout
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.widget.AppCompatEditText
import com.example.qqaihelper.R
import com.google.android.material.dialog.MaterialAlertDialogBuilder

internal fun showAudioServiceConfig(
    context: Context,
    onDismiss: () -> Unit = {},
    onContinue: (endpoint: String, key: String, model: String) -> Unit
): AlertDialog {
    val fields = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        val inset = (24 * resources.displayMetrics.density).toInt()
        setPaddingRelative(inset, 0, inset, 0)
    }
    fun field(hint: Int, type: Int) = AppCompatEditText(context).apply {
        setHint(hint)
        inputType = type
        setSingleLine(true)
        isSaveEnabled = false
        importantForAutofill = android.view.View.IMPORTANT_FOR_AUTOFILL_NO
        fields.addView(this, LinearLayout.LayoutParams(-1, -2))
    }
    val endpoint = field(R.string.audio_endpoint, InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI)
    val key = field(R.string.audio_key, InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD)
    val model = field(R.string.audio_model, InputType.TYPE_CLASS_TEXT)
    return MaterialAlertDialogBuilder(context)
        .setTitle(R.string.audio_service_config)
        .setView(fields)
        .setNegativeButton(android.R.string.cancel, null)
        .setPositiveButton(R.string.audio_continue) { _, _ ->
            onContinue(endpoint.text.toString().trim(), key.text.toString().trim(), model.text.toString().trim())
        }
        .show().also { dialog -> dialog.setOnDismissListener { key.text?.clear(); onDismiss() } }
}
