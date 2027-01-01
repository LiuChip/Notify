package com.example.qqaihelper.ui

import android.content.Context
import android.text.InputType
import android.widget.LinearLayout
import android.widget.CheckBox
import com.example.qqaihelper.bindLocalService
import com.example.qqaihelper.ai.OpenAiEndpoints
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
    val keyless = CheckBox(context).apply {
        bindLocalService(endpoint, key)
        fields.addView(this, LinearLayout.LayoutParams(-1, -2))
    }
    val model = field(R.string.audio_model, InputType.TYPE_CLASS_TEXT)
    return MaterialAlertDialogBuilder(context)
        .setTitle(R.string.audio_service_config)
        .setView(fields)
        .setNegativeButton(android.R.string.cancel, null)
        .setPositiveButton(R.string.audio_continue, null)
        .show().also { dialog ->
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val address = endpoint.text.toString().trim()
                val secret = key.text.toString().trim()
                if (secret.isBlank() && !keyless.isChecked && OpenAiEndpoints.localHttp(address)) {
                    key.error = context.getString(R.string.audio_invalid_config)
                    return@setOnClickListener
                }
                onContinue(address, secret, model.text.toString().trim())
                dialog.dismiss()
            }
            dialog.setOnDismissListener { key.text?.clear(); onDismiss() }
        }
}
