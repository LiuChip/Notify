package com.example.qqaihelper

import fi.iki.elonen.NanoHTTPD
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.lang.reflect.Proxy

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class WebhookServerTest {
    @Test
    fun queueBusyResponds503AndRetryAfterWithoutLosingRequest() {
        var callbackCalls = 0
        val server = WebhookServer(0, "token") {
            callbackCalls++
            false
        }

        val response = server.serve(session("token", "same text"))

        assertEquals(NanoHTTPD.Response.Status.SERVICE_UNAVAILABLE, response.status)
        assertEquals("5", response.getHeader("Retry-After"))
        assertEquals(1, callbackCalls)
    }

    @Test
    fun acceptedCallbackKeepsExisting200Response() {
        var received: String? = null
        val server = WebhookServer(0, "token") { message ->
            received = message
            true
        }

        val response = server.serve(session("token", "hello"))

        assertEquals(NanoHTTPD.Response.Status.OK, response.status)
        assertEquals("hello", received)
        assertNull(response.getHeader("Retry-After"))
    }

    @Test
    fun rejectedRequestsNeverReachAdmissionCallback() {
        var callbackCalls = 0
        val server = WebhookServer(0, "token") {
            callbackCalls++
            true
        }

        val wrongToken = server.serve(session("wrong", "hello"))
        val empty = server.serve(session("token", "   "))
        val oversized = server.serve(session("token", "x".repeat(501)))

        assertEquals(NanoHTTPD.Response.Status.UNAUTHORIZED, wrongToken.status)
        assertEquals(NanoHTTPD.Response.Status.BAD_REQUEST, empty.status)
        assertEquals(NanoHTTPD.Response.Status.BAD_REQUEST, oversized.status)
        assertEquals(0, callbackCalls)
    }

    private fun session(token: String, message: String): NanoHTTPD.IHTTPSession {
        val parameters = mapOf("token" to listOf(token), "msg" to listOf(message))
        return Proxy.newProxyInstance(
            NanoHTTPD.IHTTPSession::class.java.classLoader,
            arrayOf(NanoHTTPD.IHTTPSession::class.java)
        ) { _, method, _ ->
            when (method.name) {
                "getParameters" -> parameters
                "toString" -> "WebhookSessionTestDouble"
                "hashCode" -> System.identityHashCode(this)
                "equals" -> false
                else -> when (method.returnType) {
                    java.lang.Boolean.TYPE -> false
                    java.lang.Integer.TYPE -> 0
                    java.lang.Long.TYPE -> 0L
                    java.lang.Void.TYPE -> null
                    else -> null
                }
            }
        } as NanoHTTPD.IHTTPSession
    }
}
