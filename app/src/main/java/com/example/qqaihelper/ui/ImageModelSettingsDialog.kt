package com.example.qqaihelper.ui

import android.app.Activity
import android.app.AlertDialog
import android.os.Build
import android.text.InputType
import android.view.View
import android.widget.CheckBox
import com.example.qqaihelper.bindLocalService
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.example.qqaihelper.ai.ImageModelSettings

/** Independent form; does not participate in saving text or local model settings. */
internal object ImageModelSettingsDialog {
    class Labels(
        val title: String,
        val explicit: String,
        val inheritHint: String,
        val endpoint: String,
        val key: String,
        val savedKey: String,
        val model: String,
        val invalid: String,
    )

    fun show(activity: Activity, settings: ImageModelSettings, labels: Labels): AlertDialog {
        val state = settings.formState()
        val explicit = CheckBox(activity).apply {
            tag = "image-model-explicit"
            text = labels.explicit
            isChecked = state.explicit
        }
        val endpoint = field(activity, "image-model-endpoint", labels.endpoint, InputType.TYPE_TEXT_VARIATION_URI)
            .apply { setText(state.endpoint) }
        val key = field(activity, "image-model-key", if (state.hasKey) labels.savedKey else labels.key,
            InputType.TYPE_TEXT_VARIATION_PASSWORD)
        val model = field(activity, "image-model-name", labels.model, InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS)
            .apply { setText(state.model) }
        val keyless = CheckBox(activity).apply {
            tag = "image-model-keyless"
            bindLocalService(endpoint, key, state.keyless)
        }
        val fields = LinearLayout(activity).apply {
            tag = "image-model-fields"
            orientation = LinearLayout.VERTICAL
            addView(endpoint)
            addView(key)
            addView(keyless)
            addView(model)
            visibility = if (explicit.isChecked) View.VISIBLE else View.GONE
        }
        val inheritHint = TextView(activity).apply {
            text = labels.inheritHint
            visibility = if (explicit.isChecked) View.GONE else View.VISIBLE
        }
        explicit.setOnCheckedChangeListener { _, checked ->
            fields.visibility = if (checked) View.VISIBLE else View.GONE
            inheritHint.visibility = if (checked) View.GONE else View.VISIBLE
        }
        val inset = (24 * activity.resources.displayMetrics.density).toInt()
        val content = ScrollView(activity).apply {
            isSaveEnabled = false
            isSaveFromParentEnabled = false
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
            }
            addView(LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(inset, 0, inset, inset)
                addView(explicit)
                addView(inheritHint)
                addView(fields)
            })
        }
        val dialog = AlertDialog.Builder(activity)
            .setTitle(labels.title)
            .setView(content)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(android.R.string.ok, null)
            .show()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            if (!explicit.isChecked) {
                if (!settings.saveInherit()) {
                    explicit.error = labels.invalid
                    return@setOnClickListener
                }
            } else if (!settings.saveExplicit(endpoint.text.toString(), key.text.toString(), model.text.toString(), keyless.isChecked)) {
                endpoint.error = labels.invalid
                return@setOnClickListener
            }
            dialog.dismiss()
        }
        return dialog
    }

    private fun field(activity: Activity, fieldTag: String, label: String, variation: Int) = EditText(activity).apply {
        tag = fieldTag
        hint = label
        inputType = InputType.TYPE_CLASS_TEXT or variation
        setSingleLine()
        isSaveEnabled = false
        isSaveFromParentEnabled = false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
            imeOptions = imeOptions or android.view.inputmethod.EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
        }
    }
}
