package com.example.qqaihelper.ai

import android.content.Context
import android.content.SharedPreferences
import com.example.qqaihelper.AiOptionsActivity
import com.example.qqaihelper.security.DeviceKey
import java.util.Base64
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Read an endpoint and its credential from the same preferences snapshot. */
internal class ModelCredentials(
    private val key: (Boolean) -> SecretKey? = { create -> DeviceKey.get("model-credentials-v1", create) },
) {
    enum class Slot(val file: String, val endpoint: String) {
        TEXT(AiOptionsActivity.PREFS_NAME, AiOptionsActivity.KEY_API_URL),
        IMAGE("image_model_settings", "endpoint")
    }

    fun read(values: Map<String, *>, slot: Slot): String? {
        if (SEALED !in values) return (values[LEGACY] as? String)?.trim()?.takeIf { it.isNotEmpty() }
        val payload = values[SEALED] as? String ?: return null
        val endpoint = values[slot.endpoint] as? String ?: return null
        return try {
            decrypt(slot, endpoint, payload)
        } catch (_: Exception) {
            // Never expose a provider exception or fall back to stale plaintext.
            null
        }
    }

    /** null means missing/unreadable. Only an explicit local opt-in produces an empty key. */
    fun requestKey(values: Map<String, *>, slot: Slot): String? =
        if (permitsKeyless(values, slot)) "" else read(values, slot)

    fun migrate(prefs: SharedPreferences, slot: Slot): Boolean = synchronized(lock) {
        val original = prefs.all
        if (LEGACY !in original) return true
        if (SEALED in original) return false
        val secret = original[LEGACY] as? String ?: return false
        val endpoint = (original[slot.endpoint] as? String).orEmpty()
        if (slot.endpoint in original && original[slot.endpoint] !is String) return false
        write(prefs, slot, endpoint, secret.trim()) {}
    }

    /** Encrypt and verify before touching the editor. Publish the entire tuple in one edit. */
    fun write(
        prefs: SharedPreferences, slot: Slot, endpoint: String, secret: String,
        keyless: Boolean = false,
        configure: SharedPreferences.Editor.(String) -> Unit,
    ): Boolean = synchronized(lock) {
        try {
            val localOrigin = if (keyless) {
                if (secret.isNotEmpty()) return false
                origin(endpoint) ?: return false
            } else null
            val encoded = if (secret.isEmpty()) null else {
                val cipher = Cipher.getInstance(TRANSFORMATION)
                cipher.init(Cipher.ENCRYPT_MODE, checkNotNull(key(true)))
                cipher.updateAAD(aad(slot, endpoint))
                check(cipher.iv.size == IV_SIZE)
                val encoded = Base64.getEncoder().encodeToString(cipher.iv + cipher.doFinal(secret.toByteArray()))
                check(decrypt(slot, endpoint, encoded) == secret)
                encoded
            }
            val previous = prefs.all
            // Encrypting an unchanged legacy credential must preserve the fingerprints used
            // by existing task bindings and explicit attachment confirmations.
            val oldIdentity = previous[IDENTITY] as? String ?: "unbound".takeIf { LEGACY in previous }
            val identity = oldIdentity?.takeIf {
                previous[slot.endpoint] == endpoint && (
                    (secret.isNotEmpty() && read(previous, slot) == secret) ||
                        (keyless && permitsKeyless(previous, slot))
                )
            } ?: UUID.randomUUID().toString()
            prefs.edit().apply { configure(identity) }.putString(slot.endpoint, endpoint).putString(IDENTITY, identity)
                .remove(LEGACY).putString(SEALED, encoded).putString(KEYLESS, localOrigin).commit()
        } catch (_: Exception) {
            false
        }
    }

    fun clearImage(prefs: SharedPreferences) = synchronized(lock) { prefs.edit().clear().commit() }

    private fun decrypt(slot: Slot, endpoint: String, encoded: String): String {
        val bytes = Base64.getDecoder().decode(encoded)
        require(bytes.size > IV_SIZE + 16)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, checkNotNull(key(false)), GCMParameterSpec(128, bytes, 0, IV_SIZE))
        cipher.updateAAD(aad(slot, endpoint))
        return cipher.doFinal(bytes, IV_SIZE, bytes.size - IV_SIZE).toString(Charsets.UTF_8)
    }

    private fun aad(slot: Slot, endpoint: String) = "v1:${slot.file}:$endpoint".toByteArray()

    companion object {
        const val KEYLESS = "local_no_key_origin"

        private fun origin(endpoint: String): String? =
            OpenAiEndpoints.parse(endpoint)?.takeIf { it.isLocalHttp }?.let { "${it.host}:${it.port}" }

        fun permitsKeyless(values: Map<String, *>, slot: Slot): Boolean {
            if (SEALED in values || LEGACY in values) return false
            val expected = values[KEYLESS] as? String ?: return false
            return expected == origin(values[slot.endpoint] as? String ?: return false)
        }

        const val LEGACY = AiOptionsActivity.KEY_API_KEY
        const val SEALED = "api_key_encrypted_v1"
        const val IDENTITY = "api_key_configuration_identity"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val IV_SIZE = 12
        private val lock = Any()

        fun hasKey(values: Map<String, *>): Boolean =
            ((if (SEALED in values) values[SEALED] else values[LEGACY]) as? String)?.isNotBlank() == true

        fun migrateOnStartup(context: Context) {
            val pending = Slot.entries.associateWith { context.getSharedPreferences(it.file, Context.MODE_PRIVATE) }
                .filterValues { it.contains(LEGACY) }
            if (pending.isEmpty()) return
            kotlin.concurrent.thread(name = "model-key-migration") {
                val credentials = ModelCredentials()
                pending.forEach { (slot, prefs) -> credentials.migrate(prefs, slot) }
            }
        }
    }
}
