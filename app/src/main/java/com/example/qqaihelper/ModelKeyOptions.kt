package com.example.qqaihelper

import android.app.Activity
import android.view.View
import android.widget.CheckBox
import android.widget.EditText
import android.widget.TextView
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import com.example.qqaihelper.ai.OpenAiEndpoints
import com.example.qqaihelper.ai.CloudModelSettings

internal fun Activity.bindModelKeyOptions(settings: CloudModelSettings, field: EditText): CheckBox {
    val options = findViewById<View>(R.id.modelKeyOptions)
    options.visibility = if (settings.hasKey) View.VISIBLE else View.GONE
    findViewById<TextView>(R.id.modelKeyHint).setText(
        if (settings.migrationPending) R.string.config_key_pending else R.string.ai_image_model_key_saved,
    )
    field.imeOptions = field.imeOptions or android.view.inputmethod.EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
    return findViewById<CheckBox>(R.id.clearSavedModelKey).apply {
        isChecked = false
        setOnCheckedChangeListener { _, checked ->
            if (checked) field.text.clear()
            field.isEnabled = !checked
        }
    }
}

/** A blank field on its own must never opt into anonymous access. */
internal fun CheckBox.bindLocalService(
    endpoint: EditText,
    key: EditText,
    saved: Boolean = false,
    clear: CheckBox? = null,
) {
    setText(R.string.device_model_keyless)
    minimumHeight = resources.getDimensionPixelSize(R.dimen.notify_touch_target_min)
    isSaveEnabled = false
    isVisible = OpenAiEndpoints.localHttp(endpoint.text.toString())
    setOnCheckedChangeListener { _, checked ->
        if (checked) {
            clear?.isChecked = false
            key.text.clear()
        }
        clear?.isEnabled = !checked
        key.isEnabled = !checked && clear?.isChecked != true
    }
    isChecked = isVisible && saved
    endpoint.doAfterTextChanged { text ->
        isChecked = false
        isVisible = OpenAiEndpoints.localHttp(text.toString())
    }
}
