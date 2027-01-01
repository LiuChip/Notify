package com.example.qqaihelper.ai

import android.content.SharedPreferences
import com.example.qqaihelper.AiOptionsActivity
import java.security.MessageDigest

/** A per-purpose opt-in. No key, URL, model list or prompt is persisted in the binding. */
internal class ModelBindingStore(private val preferences: SharedPreferences) {
    enum class Source { PRIMARY, EXPLICIT, INVALID }
    data class Selection(val model: String, val source: Source)

    fun bind(
        purpose: String, model: String, identity: String, detected: ProviderCapabilities? = null,
        serviceId: String? = null, target: Map<String, *> = preferences.all,
    ): Boolean = synchronized(lock) {
        require(purpose in purposes && model.isNotBlank() && model.length <= 256 && model.none(Char::isISOControl))
        if (identity != fingerprint(target)) return@synchronized false
        preferences.edit().putString(key(purpose), model)
            .putString(serviceKey(purpose), serviceId)
            .putString(fingerprintKey(purpose), identity)
            .putString(capabilityKey(purpose), detected?.let(ModelMetadata::encode)).commit()
    }

    fun clear(purpose: String) = synchronized(lock) {
        preferences.edit().remove(key(purpose)).remove(fingerprintKey(purpose))
            .remove(serviceKey(purpose)).remove(capabilityKey(purpose)).commit()
    }

    /** A pre-upgrade binding belongs to the original account, even if the default changes. */
    fun target(purpose: String, values: Map<String, *>): String? {
        if (purpose !in purposes || key(purpose) !in values) return null
        return values[serviceKey(purpose)] as? String ?: ModelServices.ORIGINAL
    }

    fun overlay(purpose: String, settings: Map<String, *>, global: Map<String, *>): Map<String, *> =
        settings + global.filterKeys { it == key(purpose) || it.startsWith("task_model.$purpose.") }

    fun selection(purpose: String, values: Map<String, *> = preferences.all): Selection {
        val primary = (values[AiOptionsActivity.KEY_MODEL_NAME] as? String).orEmpty().trim()
        val override = values[key(purpose)] as? String
        if (purpose !in purposes || override.isNullOrBlank()) return Selection(primary, Source.PRIMARY)
        return if (values[fingerprintKey(purpose)] == fingerprint(values)) Selection(override, Source.EXPLICIT)
        else Selection(primary, Source.INVALID)
    }

    fun capabilities(purpose: String, values: Map<String, *>): ProviderCapabilities {
        if (selection(purpose, values).source != Source.EXPLICIT) return ProviderCapabilities.TEXT_ONLY
        // A task binding never grants permission to send attachments.
        return ModelMetadata.decode(values[capabilityKey(purpose)])?.copy(imageInput = false, fileInput = false)
            ?: ProviderCapabilities.TEXT_ONLY
    }

    // A delayed response from an old account must never invalidate a later selection.
    fun refresh(
        identity: String,
        available: Set<String>,
        declarations: Map<String, ProviderCapabilities?> = emptyMap(),
        serviceId: String = ModelServices.ORIGINAL, settings: Map<String, *> = preferences.all,
    ) = synchronized(lock) {
        val global = preferences.all
        if (identity != fingerprint(settings)) return@synchronized
        val editor = preferences.edit()
        for (purpose in purposes) {
            if (target(purpose, global) != serviceId) continue
            val values = overlay(purpose, settings, global)
            val current = selection(purpose, values)
            if (current.source != Source.EXPLICIT) continue
            if (current.model !in available) {
                editor.remove(fingerprintKey(purpose)).remove(capabilityKey(purpose))
            } else if (current.model in declarations) {
                editor.putString(capabilityKey(purpose), declarations[current.model]?.let(ModelMetadata::encode))
            }
        }
        editor.apply()
    }

    fun unavailable(identity: String, purpose: String, model: String) = synchronized(lock) {
        val values = preferences.all
        if (identity == values[fingerprintKey(purpose)] && values[key(purpose)] == model) {
            preferences.edit().remove(fingerprintKey(purpose)).apply()
        }
    }

    fun fingerprint(values: Map<String, *> = preferences.all): String {
        val endpoint = (values[AiOptionsActivity.KEY_API_URL] as? String).orEmpty().trim()
        val credentialIdentity = values[ModelCredentials.IDENTITY] as? String ?: "unbound"
        val bytes = "$endpoint|$credentialIdentity".toByteArray()
        return MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
    }

    private fun serviceKey(purpose: String) = "task_model.$purpose.service"
    private fun capabilityKey(purpose: String) = "task_model.$purpose.capabilities"
    private fun key(purpose: String) = "task_model.$purpose"
    private fun fingerprintKey(purpose: String) = "task_model.$purpose.fingerprint"

    companion object {
        private val lock = Any()
        // The chat composer (including shared media) always uses the selected primary model.
        val purposes = listOf("notification_filter", "notification", "analysis", "document", "organizer",
            "subtask_decomposition", "tool_learning", "tool_relearn")
    }
}
