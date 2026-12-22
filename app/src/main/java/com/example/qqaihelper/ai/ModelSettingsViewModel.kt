package com.example.qqaihelper.ai

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import com.example.qqaihelper.AiOptionsActivity
import com.example.qqaihelper.localllm.LocalLlmManager

/** Read-only summary consumed by SettingsFragment; secrets are never exposed to the UI model. */
class ModelSettingsViewModel(application: Application) : AndroidViewModel(application) {
    fun summary(): Summary {
        val context = getApplication<Application>()
        val prefs = context.getSharedPreferences(AiOptionsActivity.PREFS_NAME, android.content.Context.MODE_PRIVATE)
        val values = prefs.all
        val local = values[AiOptionsActivity.KEY_LOCAL_MODEL_ENABLED] == true
        return if (local) {
            Summary(local = true, configured = LocalLlmManager.currentPlugin(context) != null)
        } else {
            Summary(
                local = false,
                configured = ModelCredentials.hasKey(values) &&
                    OpenAiEndpoints.parse((values[AiOptionsActivity.KEY_API_URL] as? String).orEmpty()) != null &&
                    !(values[AiOptionsActivity.KEY_MODEL_NAME] as? String).isNullOrBlank(),
            )
        }
    }

    data class Summary(val local: Boolean, val configured: Boolean)
}
