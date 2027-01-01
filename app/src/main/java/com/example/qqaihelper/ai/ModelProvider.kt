package com.example.qqaihelper.ai

import android.content.Context
import android.content.SharedPreferences
import com.example.qqaihelper.AiOptionsActivity
import com.example.qqaihelper.localllm.LocalLlmManager

/** Centralizes cloud/local selection; both providers implement the same [LlmClient] contract. */
internal class ModelProvider(
    private val preferences: SharedPreferences,
    private val localRuntime: LocalRuntime,
    private val credentials: ModelCredentials = ModelCredentials(),
    private val services: ModelServices? = null,
) {
    fun createClient(
        purpose: String = "general",
        onUsage: ((ModelUsageReport) -> Unit)? = null,
        selected: ServiceModel? = null,
        requireLocal: Boolean = false,
    ): OpenAiCompatibleClient {
        check(services != null || (selected == null && !requireLocal))
        val values = services?.snapshot(purpose, selected, requireLocal) ?: preferences.all
        val bindings = ModelBindingStore(preferences)
        val selection = bindings.selection(purpose, values)
        if (selection.source == ModelBindingStore.Source.INVALID) {
            throw LlmException("任务模型已失效，请在模型设置中重新选择或改为跟随主模型。",
                kind = LlmException.Kind.CONFIGURATION)
        }
        if (values[AiOptionsActivity.KEY_LOCAL_MODEL_ENABLED] == true &&
            selection.source != ModelBindingStore.Source.EXPLICIT) {
            val pluginId = localRuntime.currentPluginId()
                ?: throw LlmException("本地模型已启用但未选择插件", kind = LlmException.Kind.CONFIGURATION)
            val port = (values[AiOptionsActivity.KEY_LOCAL_MODEL_PORT] as? String)
                ?.toIntOrNull()?.takeIf { it in 1024..65535 }
                ?: LocalLlmManager.DEFAULT_PORT
            if (!localRuntime.start(port)) throw LlmException("本地模型服务启动失败", kind = LlmException.Kind.CONFIGURATION)
            return OpenAiCompatibleClient(
                localRuntime.endpoint(port), LOCAL_API_KEY, pluginId,
                localModel = true, callPurpose = purpose, onUsage = onUsage,
            )
        }

        // An explicit task or conversation must not interrupt the active built-in model.
        if (services?.localEnabled != true) localRuntime.stop()
        fun required(key: String): String = (values[key] as? String)?.trim()?.takeIf(String::isNotEmpty)
            ?: throw LlmException("云端 API 缺少配置：$key", kind = LlmException.Kind.CONFIGURATION)
        val endpoint = required(AiOptionsActivity.KEY_API_URL)
        val apiKey = credentials.requestKey(values, ModelCredentials.Slot.TEXT)
            ?: throw LlmException(
                if (ModelCredentials.SEALED in values) "无法读取已保存的密钥，请解锁设备或重新配置"
                else "云端 API 缺少配置：${AiOptionsActivity.KEY_API_KEY}",
                kind = LlmException.Kind.CONFIGURATION,
            )
        val primary = required(AiOptionsActivity.KEY_MODEL_NAME)
        val identity = bindings.fingerprint(values)
        val model = selected?.model ?: selection.model
        return OpenAiCompatibleClient(
            endpoint, apiKey, model,
            capabilities = when {
                model == primary -> ModelCapabilitiesStore(preferences).resolve(values)
                selected != null -> ModelServices.catalogCapabilities(values, model)
                else -> bindings.capabilities(purpose, values)
            },
            callPurpose = purpose,
            onUsage = onUsage,
            onModelUnavailable = if (selection.source == ModelBindingStore.Source.EXPLICIT) {
                { bindings.unavailable(identity, purpose, selection.model) }
            } else null,
        )
    }

    companion object {
        private const val LOCAL_API_KEY = "sk-local"

        fun from(
            context: Context,
            purpose: String = "general",
            onUsage: ((ModelUsageReport) -> Unit)? = null,
            selected: ServiceModel? = null,
            requireLocal: Boolean = false,
        ): OpenAiCompatibleClient = ModelProvider(
            context.getSharedPreferences(AiOptionsActivity.PREFS_NAME, Context.MODE_PRIVATE),
            AndroidLocalRuntime(context.applicationContext),
            services = ModelServices(context),
        ).createClient(purpose, onUsage, selected, requireLocal)
    }
}

internal interface LocalRuntime {
    fun currentPluginId(): String?
    fun start(port: Int): Boolean
    fun stop()
    fun endpoint(port: Int): String
}

private class AndroidLocalRuntime(private val context: Context) : LocalRuntime {
    override fun currentPluginId(): String? = LocalLlmManager.currentPlugin(context)?.id
    override fun start(port: Int): Boolean = LocalLlmManager.startServer(context, port)
    override fun stop() = LocalLlmManager.stopServer()
    override fun endpoint(port: Int): String = LocalLlmManager.localEndpoint(port)
}
