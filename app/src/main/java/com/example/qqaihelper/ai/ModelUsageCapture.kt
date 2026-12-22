package com.example.qqaihelper.ai

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

/** One capture per outbound inference request. Validation and model discovery make no calls. */
internal class ModelUsageCapture(
    private val model: String,
    private val purpose: String,
    private val local: Boolean,
    private val reporter: ((ModelUsageReport) -> Unit)?,
) {
    // One writer (OkHttp callback), one reader (request coroutine, potentially cancelled).
    @Volatile private var observed: ProviderTokenUsage? = null

    fun observe(usage: ProviderTokenUsage) {
        // Streaming usage values are snapshots. Repeated fields replace earlier values.
        val previous = observed
        val latest = ProviderTokenUsage(
            usage.promptTokens.validCount() ?: previous?.promptTokens,
            usage.completionTokens.validCount() ?: previous?.completionTokens,
            usage.totalTokens.validCount() ?: previous?.totalTokens,
        )
        if (latest.promptTokens == null && latest.completionTokens == null && latest.totalTokens == null) return
        // LocalLlmServer currently emits a synthetic all-zero usage object for every response.
        if (local && latest.promptTokens == 0L && latest.completionTokens == 0L && latest.totalTokens == 0L) return
        observed = latest
    }

    suspend fun <T> track(request: suspend () -> T): T {
        var success = false
        try {
            return request().also { success = true }
        } finally {
            val callback = reporter
            if (callback != null) {
                val report = ModelUsageReport(
                    model.take(256), purpose.take(64), if (local) "local" else "cloud", success, observed,
                )
                withContext(NonCancellable) {
                    withContext(Dispatchers.IO) { runCatching { callback(report) } }
                }
            }
        }
    }

    // Bound untrusted counters to keep SQLite sums of the retained window in Long range.
    private fun Long?.validCount() = this?.takeIf { it in 0..(Long.MAX_VALUE / 2_000) }
}
