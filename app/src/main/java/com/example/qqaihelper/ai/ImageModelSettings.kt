package com.example.qqaihelper.ai

import android.content.Context

/** Resolves image-only settings without starting a local service or making any request. */
internal class ImageModelSettings(
    private val context: Context,
    private val credentials: ModelCredentials = ModelCredentials(),
) {
    sealed interface Resolution {
        class Ready(val endpoint: ImageEndpoint) : Resolution
        data object InvalidConfiguration : Resolution
        data object InheritedLocalUnsupported : Resolution
    }

    /** Values for the settings form; deliberately does not expose the saved credential. */
    class FormState(val explicit: Boolean, val endpoint: String, val model: String, val hasKey: Boolean)

    private val imagePreferences get() = context.getSharedPreferences(IMAGE_PREFS, Context.MODE_PRIVATE)

    fun resolve(): Resolution {
        val image = imagePreferences.all
        if (image.isNotEmpty()) {
            // Corrupt, partial or unknown explicit settings must never read the text configuration.
            if (image[MODE] != EXPLICIT) return Resolution.InvalidConfiguration
            return resolveTriple(image, ModelCredentials.Slot.IMAGE, MODEL)
        }
        val text = context.getSharedPreferences(TEXT_PREFS, Context.MODE_PRIVATE).all
        when (text[LOCAL_ENABLED]) {
            true -> return Resolution.InheritedLocalUnsupported
            false, null -> Unit
            else -> return Resolution.InvalidConfiguration
        }
        return resolveTriple(text, ModelCredentials.Slot.TEXT, TEXT_MODEL)
    }

    fun formState(): FormState {
        val image = imagePreferences.all
        return FormState(
            explicit = image.isNotEmpty(),
            endpoint = image.string(ENDPOINT),
            model = image.string(MODEL),
            hasKey = image[MODE] == EXPLICIT && ModelCredentials.hasKey(image),
        )
    }

    /** A blank input can only reuse the currently saved image key for the same HTTPS origin. */
    fun saveExplicit(endpoint: String, key: String, model: String): Boolean {
        val url = endpoint.trim()
        val modelName = model.trim()
        val newKey = key.trim()
        val prefs = imagePreferences
        val current = prefs.all
        val effectiveKey = newKey.ifEmpty {
            if (current[MODE] != EXPLICIT) return false
            credentials.read(current, ModelCredentials.Slot.IMAGE) ?: return false
        }
        val candidate = endpointOrNull(url, effectiveKey, modelName) ?: return false
        if (newKey.isEmpty()) {
            val old = endpointOrNull(current.string(ENDPOINT), effectiveKey, current.string(MODEL)) ?: return false
            if (old.displayDestination != candidate.displayDestination) return false
        }
        return credentials.write(prefs, ModelCredentials.Slot.IMAGE, url, effectiveKey) {
            clear().putString(MODE, EXPLICIT).putString(MODEL, modelName)
        }
    }

    fun saveInherit() = credentials.clearImage(imagePreferences)

    private fun resolveTriple(values: Map<String, *>, slot: ModelCredentials.Slot, modelKey: String): Resolution =
        endpointOrNull(values.string(slot.endpoint), credentials.read(values, slot).orEmpty(), values.string(modelKey))
            ?.let { Resolution.Ready(it) } ?: Resolution.InvalidConfiguration

    private fun endpointOrNull(url: String, key: String, model: String): ImageEndpoint? = try {
        ImageEndpoint(url, key, model)
    } catch (error: ImageRecognitionException) {
        if (error.reason != ImageRecognitionException.Reason.INVALID_CONFIGURATION) throw error
        null
    }

    private fun Map<String, *>.string(name: String): String = (this[name] as? String)?.trim().orEmpty()

    private companion object {
        const val IMAGE_PREFS = "image_model_settings"
        const val TEXT_PREFS = "app_settings"
        const val MODE = "mode"
        const val EXPLICIT = "explicit"
        const val ENDPOINT = "endpoint"
        const val MODEL = "model"
        const val TEXT_MODEL = "model_name"
        const val LOCAL_ENABLED = "local_model_enabled"
    }
}
