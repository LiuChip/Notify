package com.example.qqaihelper.ai

import android.content.Context
import android.content.SharedPreferences
import com.example.qqaihelper.AiOptionsActivity
import com.example.qqaihelper.AiOptionsActivity.Companion.KEY_API_URL
import com.example.qqaihelper.AiOptionsActivity.Companion.KEY_LOCAL_MODEL_ENABLED
import com.example.qqaihelper.AiOptionsActivity.Companion.KEY_MODEL_NAME
import com.example.qqaihelper.R
import java.util.UUID
import org.json.JSONObject

internal data class ServiceInfo(val id: String, val name: String, val model: String, val count: Int)
internal data class ServiceModel(val serviceId: String, val model: String, val name: String, val identity: String)

/**
 * Upgrade in place. The first service keeps the original file and its existing credential,
 * binding fingerprints and capability confirmations. Additional files have opaque IDs.
 * Publish a new ID only after the complete service (including its encrypted key) commits.
 */
internal class ModelServices(context: Context, private val credentials: ModelCredentials = ModelCredentials()) {
    private val app = context.applicationContext
    private val root = app.getSharedPreferences(AiOptionsActivity.PREFS_NAME, Context.MODE_PRIVATE)
    private val bindings = ModelBindingStore(root)

    val defaultId: String get() = root.getString(DEFAULT, ORIGINAL) ?: ORIGINAL
    val localEnabled: Boolean get() = root.getBoolean(KEY_LOCAL_MODEL_ENABLED, false)
    fun newId(): String = UUID.randomUUID().toString()

    private fun ids(): Set<String> = root.getStringSet(IDS, emptySet()).orEmpty().filterTo(linkedSetOf()) {
        ID.matches(it)
    }

    fun preferences(id: String): SharedPreferences {
        if (id == ORIGINAL) return root
        require(ID.matches(id))
        return app.getSharedPreferences("model_service_" + id, Context.MODE_PRIVATE)
    }

    private fun hasOriginal(): Boolean = listOf(NAME, KEY_API_URL, KEY_MODEL_NAME,
        ModelCredentials.SEALED, ModelCredentials.LEGACY).any(root::contains)

    private fun exists(id: String): Boolean =
        if (id == ORIGINAL) hasOriginal() else id in ids() && preferences(id).contains(NAME)

    fun name(id: String): String = preferences(id).getString(NAME, null)
        ?: if (id == ORIGINAL) app.getString(R.string.service_original_name) else ""

    private fun serviceIds() = buildList {
        if (hasOriginal()) add(ORIGINAL)
        addAll(ids().sortedBy { name(it).lowercase() })
    }

    fun validName(id: String, name: String): Boolean {
        val label = name.trim()
        return label.length in 1..40 && label.none(Char::isISOControl) &&
            serviceIds().none { it != id && name(it).equals(label, ignoreCase = true) }
    }

    fun list(): List<ServiceInfo> = synchronized(lock) {
        serviceIds().map { id ->
            val values = preferences(id).all
            ServiceInfo(id, name(id), values.model(), choices(values).size)
        }
    }

    fun models(): List<ServiceModel> = synchronized(lock) {
        serviceIds().flatMap { id ->
            val values = preferences(id).all
            val identity = bindings.fingerprint(values)
            val label = name(id)
            choices(values).keys.map { ServiceModel(id, it, label, identity) }
        }
    }

    fun primary(): ServiceModel? = synchronized(lock) {
        if (localEnabled) return null
        val id = defaultId
        if (!exists(id)) return null
        val values = preferences(id).all
        values.model().takeIf(::validModel)?.let { ServiceModel(id, it, name(id), bindings.fingerprint(values)) }
    }

    fun find(serviceId: String, model: String, identity: String): ServiceModel? = synchronized(lock) {
        if (!exists(serviceId)) return null
        val values = preferences(serviceId).all
        if (bindings.fingerprint(values) != identity || model !in choices(values)) return null
        ServiceModel(serviceId, model, name(serviceId), identity)
    }

    fun capabilities(model: ServiceModel?): ProviderCapabilities = synchronized(lock) {
        if (model == null && localEnabled) return ProviderCapabilities.TEXT_ONLY
        val id = model?.serviceId ?: defaultId
        if (!exists(id)) return ProviderCapabilities.TEXT_ONLY
        val settings = preferences(id)
        val values = settings.all
        if (model != null && bindings.fingerprint(values) != model.identity) return ProviderCapabilities.TEXT_ONLY
        if (model == null || model.model == values.model()) ModelCapabilitiesStore(settings).resolve(values)
        else choices(values)[model.model].withoutMedia()
    }

    fun save(
        serviceId: String, name: String, endpoint: String, input: String, model: String, clear: Boolean,
        keyless: Boolean, effective: ProviderCapabilities, detected: ProviderCapabilities?, overrides: Set<String>?,
        catalog: List<DiscoveredModel>?,
    ): Boolean = synchronized(lock) {
        if (!validName(serviceId, name) || (model.isNotEmpty() && !validModel(model))) return false
        if (serviceId != ORIGINAL && !ID.matches(serviceId)) return false
        val prefs = preferences(serviceId)
        val previous = prefs.all
        val wasEmpty = !hasOriginal() && ids().isEmpty()
        val directory = catalog?.filter { validModel(it.id) }?.associate { it.id to it.capabilities }
        val saved = CloudModelSettings(prefs, credentials).save(endpoint, input, model, clear, keyless) { identity ->
            val target = mapOf(KEY_API_URL to endpoint, KEY_MODEL_NAME to model, ModelCredentials.IDENTITY to identity)
            putString(NAME, name.trim())
            ModelCapabilitiesStore(prefs).writeTo(this, target, effective, detected, overrides)
            if (directory != null) {
                val data = JSONObject()
                directory.forEach { (id, metadata) -> data.put(id, metadata?.let(ModelMetadata::encode) ?: JSONObject.NULL) }
                putString(CATALOG, data.toString())
            } else if (previous[ModelCredentials.IDENTITY] != identity) remove(CATALOG)
        }
        if (!saved) return false
        if (serviceId != ORIGINAL && serviceId !in ids()) {
            val editor = root.edit().putStringSet(IDS, ids() + serviceId)
            if (wasEmpty) editor.putString(DEFAULT, serviceId)
            if (!editor.commit()) {
                prefs.edit().clear().apply()
                return false
            }
        }
        if (directory != null) {
            val settings = prefs.all
            bindings.refresh(bindings.fingerprint(settings), directory.keys + model, directory, serviceId, settings)
        }
        true
    }

    fun setDefault(id: String): Boolean = synchronized(lock) {
        if (!exists(id)) return false
        root.edit().putString(DEFAULT, id).putBoolean(KEY_LOCAL_MODEL_ENABLED, false).commit()
    }

    fun remove(id: String): Boolean = synchronized(lock) {
        if (!exists(id) || id == defaultId) return false
        // Leave existing task and chat references invalid. Never redirect a private request.
        if (id == ORIGINAL) {
            val editor = root.edit()
            listOf(NAME, CATALOG, KEY_API_URL, KEY_MODEL_NAME, ModelCredentials.LEGACY,
                ModelCredentials.SEALED, ModelCredentials.IDENTITY, ModelCredentials.KEYLESS).forEach(editor::remove)
            ModelCapabilitiesStore(root).clearFrom(editor)
            return editor.commit()
        } else {
            return preferences(id).edit().clear().commit() && root.edit().putStringSet(IDS, ids() - id).commit()
        }
    }

    fun bind(purpose: String, model: ServiceModel?): Boolean = synchronized(lock) {
        if (purpose !in ModelBindingStore.purposes) return false
        if (model == null) return bindings.clear(purpose)
        if (find(model.serviceId, model.model, model.identity) == null) return false
        val target = preferences(model.serviceId).all
        bindings.bind(purpose, model.model, model.identity, capabilities(model), model.serviceId, target)
    }

    fun taskModel(purpose: String): ServiceModel? = synchronized(lock) {
        val global = root.all
        val id = bindings.target(purpose, global) ?: return null
        if (!exists(id)) return null
        val values = bindings.overlay(purpose, preferences(id).all, global)
        val bound = bindings.selection(purpose, values)
        if (bound.source != ModelBindingStore.Source.EXPLICIT) return null
        ServiceModel(id, bound.model, name(id), bindings.fingerprint(values))
    }

    fun taskLabel(purpose: String): String? = synchronized(lock) {
        if (bindings.target(purpose, root.all) == null) return null
        val model = taskModel(purpose) ?: return app.getString(R.string.service_invalid_selection)
        model.name + " · " + model.model
    }

    /** Capture all routing fields at once, before the request leaves this process. */
    fun snapshot(purpose: String, selected: ServiceModel?, requireLocal: Boolean): Map<String, *> = synchronized(lock) {
        val global = root.all
        val bound = bindings.target(purpose, global)
        val local = global[KEY_LOCAL_MODEL_ENABLED] == true
        if (requireLocal && (!local || bound != null || selected != null)) invalid()
        if (local && selected == null && bound == null) return global
        val id = selected?.serviceId ?: bound ?: defaultId
        if (!exists(id) && (selected != null || bound != null || id != ORIGINAL)) invalid()
        val values = if (id == ORIGINAL) global else preferences(id).all
        val target = bindings.overlay(purpose, values, global) + (KEY_LOCAL_MODEL_ENABLED to false)
        if (selected != null && (selected.identity != bindings.fingerprint(target) ||
                selected.model !in choices(target))) invalid()
        if (bound != null && bindings.selection(purpose, target).source != ModelBindingStore.Source.EXPLICIT) invalid()
        target
    }

    fun defaultValues(): Map<String, *> = synchronized(lock) {
        val id = defaultId
        val values = if (exists(id)) preferences(id).all else emptyMap<String, Any>()
        values + (KEY_LOCAL_MODEL_ENABLED to root.all[KEY_LOCAL_MODEL_ENABLED])
    }

    private fun invalid(): Nothing = throw LlmException(app.getString(R.string.service_invalid_selection),
        kind = LlmException.Kind.CONFIGURATION)

    companion object {
        const val EXTRA_ID = "model_service_id"
        const val ORIGINAL = "original"
        private val lock = Any()
        private val ID = Regex("[a-f0-9]{8}-(?:[a-f0-9]{4}-){3}[a-f0-9]{12}")
        private const val NAME = "model_service_name"
        private const val IDS = "model_service_ids"
        private const val DEFAULT = "model_service_default"
        private const val CATALOG = "model_service_catalog"

        private fun validModel(id: String) = id.isNotBlank() && id.length <= 256 && id.none(Char::isISOControl)
        private fun Map<String, *>.model() = (get(KEY_MODEL_NAME) as? String).orEmpty().trim()
        private fun ProviderCapabilities?.withoutMedia() =
            this?.copy(imageInput = false, fileInput = false) ?: ProviderCapabilities.TEXT_ONLY

        fun catalogCapabilities(values: Map<String, *>, model: String) = choices(values)[model].withoutMedia()

        private fun choices(values: Map<String, *>): Map<String, ProviderCapabilities?> = buildMap {
            // A manually entered model is usable even on services without a directory endpoint.
            val primary = values.model()
            if (validModel(primary)) put(primary, null)
            val data = values[CATALOG] as? String ?: return@buildMap
            val directory = runCatching { JSONObject(data) }.getOrNull() ?: return@buildMap
            for (id in directory.keys()) if (validModel(id)) put(id, ModelMetadata.decode(directory.opt(id)))
        }
    }
}
