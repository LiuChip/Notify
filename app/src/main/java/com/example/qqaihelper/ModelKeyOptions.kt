package com.example.qqaihelper

import android.app.Activity
import android.view.View
import android.widget.CheckBox
import android.widget.EditText
import android.widget.TextView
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
