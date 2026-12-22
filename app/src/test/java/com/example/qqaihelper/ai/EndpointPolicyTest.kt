package com.example.qqaihelper.ai

import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class EndpointPolicyTest {
    @Test fun cleartextOnlyForBundledServerOrDebugLoopback() {
        for (host in listOf("example.test", "127.0.0.1.example.test", "localhost.example.test", "192.168.1.2")) {
            for (debug in listOf(true, false)) {
                assertNull(OpenAiEndpoints.parse("http://$host/v1", debug = debug))
                assertNull(OpenAiEndpoints.parse("http://$host/v1", localModel = true, debug = debug))
            }
        }
        val loopback = "http://127.0.0.1:8111/v1"
        assertNotNull(OpenAiEndpoints.parse(loopback, localModel = true, debug = false))
        assertNull(OpenAiEndpoints.parse(loopback, debug = false))
        assertNull(OpenAiEndpoints.parse("http://localhost/v1", debug = false))
        assertNotNull(OpenAiEndpoints.parse(loopback, debug = true))
        assertNotNull(OpenAiEndpoints.parse("https://example.test/v1", debug = false))
        assertNull(OpenAiEndpoints.parse("https://user:pass@example.test/v1", debug = false))
    }

    @Test fun cloudRequestsNeverFollowRedirectsOrPropagateResponseBodies() {
        MockWebServer().use { server ->
            val url = server.url("/v1").toString()
            val client = OpenAiCompatibleClient(url, "fixture", "model")
            server.enqueue(MockResponse().setResponseCode(307).setHeader("Location", "$url/other"))
            server.enqueue(MockResponse().setBody("hidden"))
            val error = assertThrows(LlmException::class.java) { runBlocking { client.complete("s", "u", 5000) } }
            assertEquals(307, error.httpCode)
            assertEquals(1, server.requestCount)
            val invalid = assertThrows(LlmException::class.java) { runBlocking { client.complete("s", "u", 5000) } }
            assertFalse(invalid.stackTraceToString().contains("hidden"))
            val catalog = OpenAiModelCatalogClient()
            val badKey = assertThrows(ModelEndpointException::class.java) {
                runBlocking { catalog.testConnection(url, "hidden\nvalue") }
            }
            assertFalse(badKey.stackTraceToString().contains("hidden"))
            assertEquals(2, server.requestCount)
        }
    }
}
