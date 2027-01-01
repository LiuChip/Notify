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
    @Test fun cleartextIsLimitedToExactLoopbackAuthoritiesInEveryBuild() {
        for (host in listOf(
            "example.test", "127.0.0.1.example.test", "localhost.example.test", "192.168.1.2",
            "127.0.0.2", "127.1", "localhost.", "@localhost", "%6cocalhost", "127.0.0.1@localhost",
            "example.test@127.0.0.1", "localhost:0", "localhost:65536", "[::1]",
        )) {
            assertNull(host, OpenAiEndpoints.parse("http://$host/v1"))
            assertNull(host, OpenAiEndpoints.parse("http://$host/v1", localModel = true))
        }
        for (host in listOf("localhost", "127.0.0.1", "LOCALHOST")) {
            val endpoint = "http://$host:8111/v1"
            assertNotNull(OpenAiEndpoints.parse(endpoint))
            assertEquals(8111, OpenAiEndpoints.chat(endpoint)?.port)
            assertEquals("/v1/models", OpenAiEndpoints.models(endpoint)?.encodedPath)
        }
        assertNotNull(OpenAiEndpoints.parse("https://example.test/v1"))
        assertNull(OpenAiEndpoints.parse("https://user:pass@example.test/v1"))
    }

    @Test fun explicitKeylessModelCatalogAndChatNeverSendAnAuthorizationHeader() = runBlocking {
        MockWebServer().use { server ->
            val endpoint = server.url("/v1").toString()
            server.enqueue(MockResponse().setBody("""{"data":[{"id":"phone"}]}"""))
            OpenAiModelCatalogClient().fetchModels(endpoint, "")
            assertNull(server.takeRequest().getHeader("Authorization"))
            server.enqueue(MockResponse().setHeader("Content-Type", "application/json")
                .setBody("""{"choices":[{"message":{"content":"local"},"finish_reason":"stop"}]}"""))
            val reply = OpenAiCompatibleClient(endpoint, "", "phone").complete("s", "u", 5000)
            assertEquals("local", reply)
            assertNull(server.takeRequest().getHeader("Authorization"))
        }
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
