package com.example.qqaihelper.update

import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.json.JSONException
import org.json.JSONObject

internal sealed interface NotifyUpdate {
    data class Available(val version: String, val url: String) : NotifyUpdate
    object Current : NotifyUpdate
    object Empty : NotifyUpdate
    object Failure : NotifyUpdate
}

/** Only a user-requested check uses this independent, unauthenticated client. */
internal object NotifyUpdates {
    const val REPOSITORY = "https://github.com/LiuChip/Notify"
    const val RELEASES = "$REPOSITORY/releases"
    private const val LATEST = "https://api.github.com/repos/LiuChip/Notify/releases/latest"
    private const val MAX_BYTES = 256L * 1024
    private val stable = Regex("""v?([0-9]{1,9})\.([0-9]{1,9})(?:\.([0-9]{1,9}))?""")
    private val client by lazy {
        OkHttpClient.Builder()
            .followRedirects(false)
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(8, TimeUnit.SECONDS)
            .callTimeout(12, TimeUnit.SECONDS)
            .build()
    }

    suspend fun check(current: String): NotifyUpdate = withContext(Dispatchers.IO) {
        check(current, client)
    }

    internal suspend fun check(current: String, calls: Call.Factory): NotifyUpdate {
        val request = Request.Builder()
            .url(LATEST)
            .header("Accept", "application/vnd.github+json")
            .header("User-Agent", "Notify")
            .build()
        val api = fetch(calls, request) { response ->
            val quotaExhausted = response.code == 429 ||
                (response.code == 403 && response.header("X-RateLimit-Remaining") == "0")
            if (quotaExhausted) null else evaluate(current, response)
        }
        if (api != null) return api

        // Shared networks may exhaust the anonymous API quota. Read GitHub's public
        // latest-release link without following redirects or downloading the page.
        val page = Request.Builder().url("$RELEASES/latest").header("User-Agent", "Notify").build()
        return fetch(calls, page) { response ->
            val prefix = "$RELEASES/tag/"
            val location = response.header("Location")
            if (response.isRedirect && location != null && location.startsWith(prefix)) {
                compare(current, location.removePrefix(prefix))
            } else NotifyUpdate.Failure
        } ?: NotifyUpdate.Failure
    }

    private suspend fun fetch(
        calls: Call.Factory,
        request: Request,
        read: (Response) -> NotifyUpdate?,
    ): NotifyUpdate? = suspendCancellableCoroutine { continuation ->
        val call = calls.newCall(request)
        continuation.invokeOnCancellation { call.cancel() }
        if (!continuation.isActive) return@suspendCancellableCoroutine
        val result = try {
            call.execute().use(read)
        } catch (_: IOException) {
            NotifyUpdate.Failure
        } catch (_: JSONException) {
            NotifyUpdate.Failure
        } catch (_: SecurityException) {
            NotifyUpdate.Failure
        }
        continuation.resume(result)
    }

    private fun evaluate(current: String, response: Response): NotifyUpdate {
        if (response.code == 404) return NotifyUpdate.Empty
        if (response.code != 200 || response.body == null) return NotifyUpdate.Failure
        val body = response.peekBody(MAX_BYTES + 1)
        if (body.contentLength() > MAX_BYTES) return NotifyUpdate.Failure
        val release = JSONObject(body.string())
        if (release.optBoolean("draft") || release.optBoolean("prerelease")) return NotifyUpdate.Empty
        val tag = release.opt("tag_name") as? String ?: return NotifyUpdate.Failure
        return compare(current, tag)
    }

    private fun compare(current: String, tag: String): NotifyUpdate {
        val latest = parts(tag) ?: return NotifyUpdate.Failure
        val installed = parts(current) ?: return NotifyUpdate.Failure
        val differing = latest.indices.firstOrNull { latest[it] != installed[it] } ?: return NotifyUpdate.Current
        if (latest[differing] < installed[differing]) return NotifyUpdate.Current
        // Never navigate to a URL supplied by the response.
        return NotifyUpdate.Available(tag.removePrefix("v"), "$RELEASES/tag/$tag")
    }

    // Notify 1.0 and the original GitHub tag v1.0.0 are the same version.
    private fun parts(value: String): List<Int>? =
        stable.matchEntire(value)?.groupValues?.drop(1)?.map { it.ifEmpty { "0" }.toInt() }
}
