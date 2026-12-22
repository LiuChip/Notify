package com.example.qqaihelper.ai

import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class OpenAiModelCatalogClientTest {
    private lateinit var server: MockWebServer
    private lateinit var client: OpenAiModelCatalogClient

    @Before fun setUp() {
        server = MockWebServer().apply { start() }
        client = OpenAiModelCatalogClient()
    }

    @After fun tearDown() = server.shutdown()

    @Test fun resolvesFullChatEndpointToModelsPathAndParsesProviderGroups() = runBlocking {
        server.enqueue(MockResponse().setBody("""
            {"object":"list","data":[
              {"id":"zeta-chat","owned_by":"Zeta"},
              {"id":"alpha-chat","owned_by":"Alpha"},
              {"id":"alpha-chat","owned_by":"Alpha"},
              {"id":"vendor/other","owned_by":""},
              {"id":"","owned_by":"ignored"}
            ]}
        """.trimIndent()))

        val result = client.fetchModels(server.url("/v1/chat/completions").toString(), "secret")

        assertEquals(200, result.httpCode)
        assertEquals(listOf("alpha-chat", "vendor/other", "zeta-chat"), result.models.map { it.id })
        assertEquals(listOf("Alpha", "vendor", "Zeta"), result.models.map { it.provider })
        val request: RecordedRequest = server.takeRequest()
        assertEquals("/v1/models", request.path)
        assertEquals("Bearer secret", request.getHeader("Authorization"))
        assertEquals("GET", request.method)
    }

    @Test fun readsExplicitMetadataWithoutInferringCapabilitiesFromNamesOrUrls() = runBlocking {
        server.enqueue(MockResponse().setBody("""
            {"data":[
                {"id":"vision-tools-pro"},
                {"id":"legacy","capabilities":{"tools":false,"streaming":false,"dialect":"legacy"},
                 "architecture":{"input_modalities":["text","image"]},"context_length":8192,"max_output_tokens":512},
                {"id":"reason","supported_parameters":["tools","reasoning"],"dialect":"reasoning"},
                {"id":"alien","dialect":"other","input_modalities":["file"]},
                {"id":"broken","context_length":-1,"max_output_tokens":9999999999,"capabilities":{"tools":"true"}}
            ]}
        """.trimIndent()))
        val catalog = client.fetchModels(server.url("/v1").toString(), "fake")
            .models.associate { it.id to it.capabilities }
        assertNull(catalog.getValue("vision-tools-pro"))
        assertNull(catalog.getValue("broken"))
        assertEquals(ProviderCapabilities(imageInput = true, toolCalling = false, streaming = false,
            dialect = ChatDialect.LEGACY, contextTokens = 8192, outputTokens = 512), catalog["legacy"])
        assertEquals(ProviderCapabilities(toolCalling = true, reasoning = true, dialect = ChatDialect.REASONING),
            catalog["reason"])
        assertEquals(ProviderCapabilities(textInput = false, fileInput = true, dialect = ChatDialect.UNSUPPORTED),
            catalog["alien"])
    }

    @Test fun acceptsVersionRootAndPreservesQueryParameters() {
        assertEquals("https://api.example/v1/models?tenant=x", OpenAiModelCatalogClient.modelsUrl("https://api.example/v1/?tenant=x").toString())
        assertEquals("https://api.example/v1/models?tenant=x", OpenAiModelCatalogClient.modelsUrl("https://api.example/v1/chat/completions?tenant=x").toString())
        assertEquals("https://api.example/models", OpenAiModelCatalogClient.modelsUrl("https://api.example/").toString())
    }

    @Test fun rejectsUnsupportedOrCredentialBearingUrl() {
        assertNull(OpenAiModelCatalogClient.modelsUrl("ftp://api.example/v1/chat/completions"))
        assertNull(OpenAiModelCatalogClient.modelsUrl("https://user:secret@api.example/v1/chat/completions"))
        assertNull(OpenAiModelCatalogClient.modelsUrl("not a url"))
    }

    @Test fun testConnectionReturnsHttpStatusEvenWhenNoModelsAreListed() {
        runBlocking {
            server.enqueue(MockResponse().setBody("""{"data":[]}"""))

            val response = client.testConnection(server.url("/v1/chat/completions").toString(), "key")

            assertEquals(200, response.httpCode)
            assertTrue(response.models.isEmpty())
            server.takeRequest()
        }
    }

    @Test fun httpErrorsDoNotExposeProviderBodyOrApiKey() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(401).setBody("secret body"))
        try {
            client.fetchModels(server.url("/v1/chat/completions").toString(), "test-api-key")
            throw AssertionError("Expected a sanitized endpoint exception")
        } catch (error: ModelEndpointException) {
            assertEquals("API 返回 HTTP 401", error.message)
            assertFalse(error.message.orEmpty().contains("test-api-key"))
            assertFalse(error.message.orEmpty().contains("secret body"))
        }
    }
}
