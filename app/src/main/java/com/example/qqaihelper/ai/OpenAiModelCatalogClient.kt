package com.example.qqaihelper.ai

import java.io.IOException
import java.io.InterruptedIOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.ResponseBody
import okio.Buffer
import org.json.JSONException
import org.json.JSONObject

/** A model exposed by an OpenAI-compatible GET /models endpoint. */
data class DiscoveredModel(
    val id: String,
    val provider: String
)

/** Successful response metadata is useful for the standalone connection test. */
data class ModelEndpointResponse(
    val httpCode: Int,
    val models: List<DiscoveredModel>
)

class ModelEndpointException(message: String, cause: Throwable? = null) : Exception(message, cause)

/**
 * Reads model IDs from an OpenAI-compatible endpoint without logging credentials or response bodies.
 * The configured endpoint may be either a full /chat/completions URL or a version/base URL.
 */
class OpenAiModelCatalogClient(
    private val baseClient: OkHttpClient = DEFAULT_CLIENT,
) {
    suspend fun fetchModels(endpoint: String, apiKey: String): ModelEndpointResponse = request(endpoint, apiKey)

    suspend fun testConnection(endpoint: String, apiKey: String): ModelEndpointResponse = request(endpoint, apiKey)

    private suspend fun request(endpoint: String, apiKey: String): ModelEndpointResponse {
        val url = modelsUrl(endpoint) ?: throw ModelEndpointException("API 端点地址无效")
        if (apiKey.isBlank()) throw ModelEndpointException("请先填写 API Key")
        val request = Request.Builder()
            .url(url)
            .header("Authorization", "Bearer ${apiKey.trim()}")
            .header("Accept", "application/json")
            .get()
            .build()
        val client = baseClient.newBuilder()
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(12, TimeUnit.SECONDS)
            .callTimeout(15, TimeUnit.SECONDS)
            .build()
        return try {
            withContext(Dispatchers.IO) {
                suspendCancellableCoroutine { continuation ->
                    val call = client.newCall(request)
                    continuation.invokeOnCancellation { call.cancel() }
                    if (!continuation.isActive) return@suspendCancellableCoroutine
                    continuation.resumeWith(runCatching {
                        call.execute().use { response ->
                            if (!response.isSuccessful) {
                                // Provider error bodies can echo request values; only expose the status code.
                                throw ModelEndpointException("API 返回 HTTP ${response.code}")
                            }
                            val body = response.body?.readBounded(MAX_RESPONSE_BYTES).orEmpty()
                            ModelEndpointResponse(response.code, parseModels(body))
                        }
                    })
                }
            }
        } catch (error: ModelEndpointException) {
            throw error
        } catch (_: InterruptedIOException) {
            throw ModelEndpointException("连接超时，请检查网络和端点地址")
        } catch (_: IOException) {
            throw ModelEndpointException("无法连接到 API，请检查网络和端点地址")
        }
    }

    private fun parseModels(body: String): List<DiscoveredModel> {
        val root = try {
            JSONObject(body)
        } catch (error: JSONException) {
            throw ModelEndpointException("连接成功，但模型列表不是有效 JSON", error)
        }
        val rows = root.optJSONArray("data")
            ?: throw ModelEndpointException("连接成功，但响应中没有 OpenAI 兼容的 data 模型列表")
        return buildList {
            for (index in 0 until rows.length()) {
                val item = rows.optJSONObject(index) ?: continue
                val id = item.optString("id").trim()
                if (id.isEmpty()) continue
                val owner = item.optString("owned_by").trim()
                val provider = owner.ifEmpty { id.substringBefore('/').takeIf { '/' in id } ?: "其他模型" }
                add(DiscoveredModel(id, provider))
            }
        }.distinctBy(DiscoveredModel::id).sortedWith(
            compareBy<DiscoveredModel> { it.provider.lowercase() }.thenBy { it.id.lowercase() }
        )
    }

    companion object {
        const val MAX_RESPONSE_BYTES = 2 * 1024 * 1024

        /** Resolve a configured chat endpoint to the matching models resource. */
        fun modelsUrl(endpoint: String): HttpUrl? {
            val parsed = endpoint.trim().toHttpUrlOrNull() ?: return null
            if (parsed.scheme !in setOf("http", "https") || parsed.username.isNotEmpty() || parsed.password.isNotEmpty()) {
                return null
            }
            var path = parsed.encodedPath.trimEnd('/')
            if (path.endsWith("/chat/completions", ignoreCase = true)) {
                path = path.dropLast("/chat/completions".length)
            }
            val modelsPath = (path + "/models").ifEmpty { "/models" }
            return parsed.newBuilder()
                .encodedPath(modelsPath)
                .fragment(null)
                .build()
        }

        private val DEFAULT_CLIENT = OkHttpClient.Builder()
            .followRedirects(false)
            .build()
    }
}

private fun ResponseBody.readBounded(limit: Int): String {
    val source = source()
    val buffer = Buffer()
    while (buffer.size < limit + 1L) {
        val read = source.read(buffer, minOf(8_192L, limit + 1L - buffer.size))
        if (read == -1L) break
    }
    if (buffer.size > limit) throw ModelEndpointException("模型列表响应超过允许大小")
    return buffer.readUtf8()
}
