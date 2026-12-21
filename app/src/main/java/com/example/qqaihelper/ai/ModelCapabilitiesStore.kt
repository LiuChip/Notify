package com.example.qqaihelper.ai

import android.content.SharedPreferences
import com.example.qqaihelper.AiOptionsActivity
import java.security.MessageDigest

/**
 * Explicit endpoint/model capability opt-ins bound to the saved endpoint and credential identity.
 * Stale values fail closed after endpoint, key or model selection changes.
 */
class ModelCapabilitiesStore(private val preferences: SharedPreferences) {
    fun save(capabilities: ProviderCapabilities) {
        check(preferences.edit()
            .putBoolean(KEY_IMAGE, capabilities.imageInput)
            .putBoolean(KEY_FILE, capabilities.fileInput)
            .putString(KEY_FINGERPRINT, fingerprint())
            .commit()) { "无法保存模型能力确认" }
    }

    fun resolve(values: Map<String, *> = preferences.all): ProviderCapabilities {
        val identity = fingerprint(values)
        if (values[KEY_FINGERPRINT] != identity) return ProviderCapabilities.TEXT_ONLY
        return ProviderCapabilities(
            imageInput = values[KEY_IMAGE] == true,
            fileInput = values[KEY_FILE] == true,
        )
    }

    private fun fingerprint(values: Map<String, *> = preferences.all): String {
        val endpoint = (values[AiOptionsActivity.KEY_API_URL] as? String).orEmpty().trim()
        val model = (values[AiOptionsActivity.KEY_MODEL_NAME] as? String).orEmpty().trim()
        val identity = values[ModelCredentials.IDENTITY] as? String ?: "unbound"
        return MessageDigest.getInstance("SHA-256").digest("$endpoint|$model|$identity".toByteArray())
            .joinToString("") { "%02x".format(it) }
    }

    companion object {
        private const val KEY_IMAGE = "provider_image_input_confirmed"
        private const val KEY_FILE = "provider_file_input_confirmed"
        private const val KEY_FINGERPRINT = "provider_capabilities_fingerprint"
    }
}
