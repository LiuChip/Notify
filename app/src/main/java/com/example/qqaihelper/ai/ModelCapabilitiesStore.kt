package com.example.qqaihelper.ai

import android.content.SharedPreferences
import com.example.qqaihelper.AiOptionsActivity
import java.security.MessageDigest

/**
 * Explicit endpoint/model capability opt-ins bound to the saved endpoint and credential identity.
 * Stale values fail closed after endpoint, key or model selection changes.
 */
class ModelCapabilitiesStore(private val preferences: SharedPreferences) {
    fun save(
        capabilities: ProviderCapabilities,
        detected: ProviderCapabilities? = null,
        overrides: Set<String>? = null,
    ) {
        check(writeTo(preferences.edit(), preferences.all, capabilities, detected, overrides)
            .commit()) { "无法保存模型能力确认" }
    }

    internal fun writeTo(
        editor: SharedPreferences.Editor, values: Map<String, *>, capabilities: ProviderCapabilities,
        detected: ProviderCapabilities?, overrides: Set<String>?,
    ): SharedPreferences.Editor = editor
            .putBoolean(KEY_IMAGE, capabilities.imageInput)
            .putBoolean(KEY_FILE, capabilities.fileInput)
            .putStringSet(KEY_OVERRIDES, overrides?.toSet())
            .putString(KEY_EFFECTIVE, ModelMetadata.encode(capabilities))
            .putString(KEY_DETECTED, detected?.let(ModelMetadata::encode))
            .putString(KEY_FINGERPRINT, fingerprint(values))

    fun resolve(values: Map<String, *> = preferences.all): ProviderCapabilities {
        val identity = fingerprint(values)
        if (values[KEY_FINGERPRINT] != identity) return ProviderCapabilities.TEXT_ONLY
        if (KEY_EFFECTIVE in values) return ModelMetadata.decode(values[KEY_EFFECTIVE]) ?: ProviderCapabilities.TEXT_ONLY
        // Existing installations have only the two explicitly confirmed attachment flags.
        return ProviderCapabilities(
            imageInput = values[KEY_IMAGE] == true,
            fileInput = values[KEY_FILE] == true,
        )
    }

    /** An explicit choice can equal the old catalog value. Keep that intent across refreshes. */
    fun overrides(): Set<String>? {
        val values = preferences.all
        if (values[KEY_FINGERPRINT] != fingerprint(values)) return null
        return (values[KEY_OVERRIDES] as? Set<*>)?.filterIsInstance<String>()?.toSet()
    }

    fun detected(): ProviderCapabilities? {
        val values = preferences.all
        if (values[KEY_FINGERPRINT] != fingerprint(values)) return null
        return ModelMetadata.decode(values[KEY_DETECTED])
    }

    private fun fingerprint(values: Map<String, *> = preferences.all): String {
        val endpoint = (values[AiOptionsActivity.KEY_API_URL] as? String).orEmpty().trim()
        val model = (values[AiOptionsActivity.KEY_MODEL_NAME] as? String).orEmpty().trim()
        val identity = values[ModelCredentials.IDENTITY] as? String ?: "unbound"
        return MessageDigest.getInstance("SHA-256").digest("$endpoint|$model|$identity".toByteArray())
            .joinToString("") { "%02x".format(it) }
    }

    internal fun clearFrom(editor: SharedPreferences.Editor) {
        listOf(KEY_OVERRIDES, KEY_EFFECTIVE, KEY_DETECTED, KEY_IMAGE, KEY_FILE, KEY_FINGERPRINT)
            .forEach(editor::remove)
    }

    companion object {
        private const val KEY_OVERRIDES = "provider_capabilities_overrides"
        private const val KEY_EFFECTIVE = "provider_capabilities_effective"
        private const val KEY_DETECTED = "provider_capabilities_detected"
        private const val KEY_IMAGE = "provider_image_input_confirmed"
        private const val KEY_FILE = "provider_file_input_confirmed"
        private const val KEY_FINGERPRINT = "provider_capabilities_fingerprint"
    }
}
