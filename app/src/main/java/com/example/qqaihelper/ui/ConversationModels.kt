package com.example.qqaihelper.ui

import android.content.Context
import com.example.qqaihelper.R
import com.example.qqaihelper.ai.ModelServices
import com.example.qqaihelper.ai.ProviderCapabilities
import com.example.qqaihelper.ai.ServiceModel
import org.json.JSONObject

/** Only a stable model reference belongs to a conversation. Never copy a URL or key here. */
internal class ConversationModels(private val context: Context) {
    private val services = ModelServices(context)
    private val choices = context.getSharedPreferences("chat_model_choices", Context.MODE_PRIVATE)

    data class Choice(
        val model: ServiceModel?,
        val pinned: Boolean,
        val local: Boolean,
        val label: String,
    ) {
        val unavailable get() = pinned && model == null
    }

    fun resolve(session: String): Choice {
        val saved = choices.getString(session, null)
        val pinned = saved != null
        val local = !pinned && services.localEnabled
        val selected = when {
            saved != null -> {
                val record = runCatching { JSONObject(saved) }.getOrNull()
                record?.let { services.find(it.optString("service"), it.optString("model"), it.optString("identity")) }
            }
            local -> null
            else -> services.primary()
        }
        val label = when {
            selected != null -> context.getString(R.string.chat_service_model_label, selected.name, selected.model)
            local -> context.getString(R.string.chat_service_local)
            pinned -> context.getString(R.string.chat_service_unavailable)
            else -> ""
        }
        return Choice(selected, pinned, local, label)
    }

    fun capabilities(choice: Choice): ProviderCapabilities =
        if (choice.local || choice.unavailable) ProviderCapabilities.TEXT_ONLY else services.capabilities(choice.model)

    fun select(session: String, selected: ServiceModel?): Boolean {
        if (selected == null) {
            forget(session)
            return true
        }
        if (services.find(selected.serviceId, selected.model, selected.identity) == null) return false
        val value = JSONObject().put("service", selected.serviceId)
            .put("model", selected.model).put("identity", selected.identity)
        choices.edit().putString(session, value.toString()).apply()
        return true
    }

    fun forget(session: String) = choices.edit().remove(session).apply()
}
