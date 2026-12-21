package com.example.qqaihelper.ai

import com.example.qqaihelper.BuildConfig
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** Resolve saved settings at request time, including addresses saved by older builds. */
internal object OpenAiEndpoints {
    private const val CHAT = "/chat/completions"
    private val version = Regex("v[0-9]+(?:\\.[0-9]+)*", RegexOption.IGNORE_CASE)

    fun parse(endpoint: String, localModel: Boolean = false, debug: Boolean = BuildConfig.DEBUG): HttpUrl? {
        val url = endpoint.trim().toHttpUrlOrNull() ?: return null
        if (url.username.isNotEmpty() || url.password.isNotEmpty()) return null
        return url.takeIf {
            when {
                localModel -> !it.isHttps && (it.host == "127.0.0.1" || (debug && it.host == "localhost"))
                it.isHttps -> true
                else -> debug && (it.host == "127.0.0.1" || it.host == "localhost")
            }
        }
    }

    fun models(endpoint: String): HttpUrl? {
        val url = parse(endpoint) ?: return null
        val path = url.encodedPath.trimEnd('/')
        val base = if (path.endsWith(CHAT, ignoreCase = true)) path.dropLast(CHAT.length) else path
        return url.newBuilder().encodedPath("$base/models").fragment(null).build()
    }

    fun chat(endpoint: String, localModel: Boolean = false): HttpUrl? {
        val url = parse(endpoint, localModel) ?: return null
        val path = url.encodedPath.trimEnd('/')
        val target = when {
            path.isEmpty() || version.matches(path.substringAfterLast('/')) -> path + CHAT
            path.endsWith(CHAT, ignoreCase = true) -> path
            else -> url.encodedPath // An explicit custom inference route is not a version base.
        }
        return url.newBuilder().encodedPath(target).fragment(null).build()
    }
}
