package com.example.qqaihelper.ai

import android.content.SharedPreferences
import com.example.qqaihelper.AiOptionsActivity
import com.example.qqaihelper.ai.ModelCredentials.Slot.TEXT

/** The two text settings screens share the same rules for saving and testing a key. */
internal class CloudModelSettings(
    private val prefs: SharedPreferences,
    private val credentials: ModelCredentials = ModelCredentials(),
) {
    val keyless get() = ModelCredentials.permitsKeyless(prefs.all, TEXT)
    val hasKey get() = ModelCredentials.hasKey(prefs.all)
    val migrationPending get() = prefs.contains(ModelCredentials.LEGACY)

    fun resolve(endpoint: String, input: String, keyless: Boolean = false): String? {
        val url = OpenAiEndpoints.parse(endpoint) ?: return null
        if (keyless) return "".takeIf { url.isLocalHttp && input.isEmpty() }
        if (input.isNotEmpty()) return input.takeIf { it.length <= 8192 && it.all { c -> c in '!'..'~' } }
        val saved = prefs.all
        val old = OpenAiEndpoints.parse(saved[TEXT.endpoint] as? String ?: return null) ?: return null
        if (old.scheme != url.scheme || old.host != url.host || old.port != url.port) return null
        return credentials.read(saved, TEXT)
    }

    fun save(
        endpoint: String, input: String, model: String, clear: Boolean, keyless: Boolean = false,
        details: SharedPreferences.Editor.(String) -> Unit = {},
    ): Boolean {
        if (keyless && (clear || input.isNotEmpty() || !OpenAiEndpoints.localHttp(endpoint))) return false
        if (clear && input.isNotEmpty()) return false
        if (!clear && endpoint.isNotEmpty() && OpenAiEndpoints.parse(endpoint) == null) return false
        val secret = if (keyless || clear || (input.isEmpty() && !hasKey)) "" else resolve(endpoint, input) ?: return false
        return credentials.write(prefs, TEXT, endpoint, secret, keyless) { identity ->
            details(identity)
            putString(AiOptionsActivity.KEY_MODEL_NAME, model)
        }
    }
}
