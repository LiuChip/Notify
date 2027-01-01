package com.example.qqaihelper.ai

import java.net.Proxy
import java.net.URI
import okhttp3.OkHttpClient
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** Resolve saved settings at request time, including addresses saved by older builds. */
internal object OpenAiEndpoints {
    private const val CHAT = "/chat/completions"
    private val version = Regex("v[0-9]+(?:\\.[0-9]+)*", RegexOption.IGNORE_CASE)

    fun parse(endpoint: String, localModel: Boolean = false): HttpUrl? {
        val raw = endpoint.trim()
        val url = raw.toHttpUrlOrNull() ?: return null
        if (url.username.isNotEmpty() || url.password.isNotEmpty()) return null
        if (url.isHttps) return url.takeUnless { localModel }
        // Validate the authority before OkHttp normalizes escapes, slashes or user info.
        val authority = runCatching { URI(raw).rawAuthority }.getOrNull() ?: return null
        if (!loopback.matches(authority) || !url.isLocalHttp) return null
        return url
    }

    private val loopback = Regex("""(?:localhost|127[.]0[.]0[.]1)(?::[0-9]+)?""", RegexOption.IGNORE_CASE)

    fun localHttp(endpoint: String) = parse(endpoint)?.isLocalHttp == true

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

internal val HttpUrl.isLocalHttp: Boolean
    get() = scheme == "http" && (host == "127.0.0.1" || host == "localhost")

/** A device-only service must never be routed through a network proxy. */
internal fun OkHttpClient.Builder.directIfLocal(url: HttpUrl?) = apply {
    if (url?.isLocalHttp == true) {
        proxy(Proxy.NO_PROXY)
        dns(LoopbackDns)
    }
}

private object LoopbackDns : okhttp3.Dns {
    override fun lookup(hostname: String): List<java.net.InetAddress> {
        if (hostname != "localhost" && hostname != "127.0.0.1") {
            throw java.net.UnknownHostException("Expected a loopback host")
        }
        return okhttp3.Dns.SYSTEM.lookup(hostname).filter { it.isLoopbackAddress }
    }
}
