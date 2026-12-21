package com.example.qqaihelper.ai

import android.content.Context
import android.content.SharedPreferences
import com.example.qqaihelper.AiOptionsActivity
import com.example.qqaihelper.localllm.LocalLlmManager

/** Centralizes cloud/local selection; both providers implement the same [LlmClient] contract. */
internal class ModelProvider(
    private val preferences: SharedPreferences,
    private val localRuntime: LocalRuntime,
) {
    fun createClient(): OpenAiCompatibleClient {
        if (preferences.getBoolean(AiOptionsActivity.KEY_LOCAL_MODEL_ENABLED, false)) {
            val pluginId = localRuntime.currentPluginId()
                ?: throw LlmException("本地模型已启用但未选择插件", kind = LlmException.Kind.CONFIGURATION)
            val port = preferences.getString(AiOptionsActivity.KEY_LOCAL_MODEL_PORT, null)
                ?.toIntOrNull()?.takeIf { it in 1024..65535 }
                ?: LocalLlmManager.DEFAULT_PORT
            if (!localRuntime.start(port)) throw LlmException("本地模型服务启动失败", kind = LlmException.Kind.CONFIGURATION)
            return OpenAiCompatibleClient(localRuntime.endpoint(port), LOCAL_API_KEY, pluginId, localModel = true)
        }

        // Stop the local server as soon as the saved selection is cloud, not on a later request.
        localRuntime.stop()
        val endpoint = required(AiOptionsActivity.KEY_API_URL, "云端 API 缺少配置：${AiOptionsActivity.KEY_API_URL}")
        val apiKey = required(AiOptionsActivity.KEY_API_KEY, "云端 API 缺少配置：${AiOptionsActivity.KEY_API_KEY}")
        val model = required(AiOptionsActivity.KEY_MODEL_NAME, "云端 API 缺少配置：${AiOptionsActivity.KEY_MODEL_NAME}")
        return OpenAiCompatibleClient(endpoint, apiKey, model)
    }

    private fun required(key: String, error: String): String =
        preferences.getString(key, null)?.trim()?.takeIf(String::isNotEmpty)
            ?: throw LlmException(error, kind = LlmException.Kind.CONFIGURATION)

    companion object {
        private const val LOCAL_API_KEY = "sk-local"

        fun from(context: Context): OpenAiCompatibleClient = ModelProvider(
            context.getSharedPreferences(AiOptionsActivity.PREFS_NAME, Context.MODE_PRIVATE),
            AndroidLocalRuntime(context.applicationContext),
        ).createClient()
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
