package com.example.qqaihelper.ai

import android.content.SharedPreferences
import com.example.qqaihelper.AiOptionsActivity
import java.security.MessageDigest

/** A per-purpose opt-in. No key, URL, model list or prompt is persisted in the binding. */
internal class ModelBindingStore(private val preferences: SharedPreferences) {
    enum class Source { PRIMARY, EXPLICIT, INVALID }
    data class Selection(val model: String, val source: Source)

    fun bind(purpose: String, model: String, identity: String): Boolean = synchronized(lock) {
        require(purpose in purposes && model.isNotBlank() && model.length <= 256 && model.none(Char::isISOControl))
        if (identity != fingerprint()) return@synchronized false
        preferences.edit().putString(key(purpose), model)
            .putString(fingerprintKey(purpose), identity).commit()
    }

    fun clear(purpose: String) = synchronized(lock) {
        preferences.edit().remove(key(purpose)).remove(fingerprintKey(purpose)).apply()
    }

    fun selection(purpose: String, values: Map<String, *> = preferences.all): Selection {
        val primary = (values[AiOptionsActivity.KEY_MODEL_NAME] as? String).orEmpty().trim()
        val override = values[key(purpose)] as? String
        if (purpose !in purposes || override.isNullOrBlank()) return Selection(primary, Source.PRIMARY)
        return if (values[fingerprintKey(purpose)] == fingerprint(values)) Selection(override, Source.EXPLICIT)
        else Selection(primary, Source.INVALID)
    }

    // A delayed response from an old account must never invalidate a later selection.
    fun refresh(identity: String, available: Set<String>) = synchronized(lock) {
        val values = preferences.all
        if (identity != fingerprint(values)) return@synchronized
        val editor = preferences.edit()
        for (purpose in purposes) {
            val current = selection(purpose, values)
            if (current.source == Source.EXPLICIT && current.model !in available) editor.remove(fingerprintKey(purpose))
        }
        editor.apply()
    }

    fun unavailable(identity: String, purpose: String, model: String) = synchronized(lock) {
        val values = preferences.all
        if (identity == fingerprint(values) && values[key(purpose)] == model) {
            preferences.edit().remove(fingerprintKey(purpose)).apply()
        }
    }

    fun fingerprint(values: Map<String, *> = preferences.all): String {
        val endpoint = (values[AiOptionsActivity.KEY_API_URL] as? String).orEmpty().trim()
        val credentialIdentity = values[ModelCredentials.IDENTITY] as? String ?: "unbound"
        val bytes = "$endpoint|$credentialIdentity".toByteArray()
        return MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
    }

    private fun key(purpose: String) = "task_model.$purpose"
    private fun fingerprintKey(purpose: String) = "task_model.$purpose.fingerprint"

    companion object {
        private val lock = Any()
        // The chat composer (including shared media) always uses the selected primary model.
        val purposes = listOf("notification_filter", "notification", "analysis", "document", "organizer",
            "subtask_decomposition", "tool_learning", "tool_relearn")
    }
}
