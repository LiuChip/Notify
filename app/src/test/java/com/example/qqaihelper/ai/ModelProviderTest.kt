package com.example.qqaihelper.ai

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.qqaihelper.AiOptionsActivity
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ModelProviderTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val prefs = context.getSharedPreferences(AiOptionsActivity.PREFS_NAME, Context.MODE_PRIVATE)
    private val server = MockWebServer()
    private lateinit var local: FakeLocalRuntime

    @Before fun setUp() {
        prefs.edit().clear().commit()
        local = FakeLocalRuntime(server)
        server.start()
    }

    @After fun tearDown() {
        server.shutdown()
        prefs.edit().clear().commit()
    }

    @Test fun deviceOnlyServiceWorksForEveryTaskWithoutAnImplicitFallbackOrFakeKey() = runBlocking {
        val url = server.url("/v1").toString()
        val settings = CloudModelSettings(prefs, testCredentials())
        assertTrue(settings.save(url, "", "phone", clear = false, keyless = true))
        for (purpose in ModelBindingStore.purposes + "chat") {
            server.enqueue(MockResponse().setBody("""{"choices":[{"message":{"content":"ok"}}]}"""))
            val client = ModelProvider(prefs, local).createClient(purpose)
            assertEquals("ok", client.complete("system", "user", 5_000))
            val sent = server.takeRequest()
            assertEquals(null, sent.getHeader("Authorization"))
            assertEquals("/v1/chat/completions", sent.path)
        }
        assertTrue(settings.save(url, "", "phone", clear = true))
        assertThrows(LlmException::class.java) { ModelProvider(prefs, local).createClient() }
        Unit
    }

    @Test fun cloudProviderUsesSavedEndpointAndStopsLocalRuntime() = runBlocking {
        prefs.edit().putBoolean(AiOptionsActivity.KEY_LOCAL_MODEL_ENABLED, false)
            .putString(AiOptionsActivity.KEY_API_URL, server.url("/v1/chat/completions").toString())
            .putString(AiOptionsActivity.KEY_API_KEY, "test-secret")
            .putString(AiOptionsActivity.KEY_MODEL_NAME, "cloud-model").commit()
        server.enqueue(MockResponse().setBody("""{"choices":[{"message":{"content":"ok"}}]}"""))
        val client = ModelProvider(prefs, local).createClient()
        assertEquals("ok", client.complete("system", "user", 5_000))
        assertEquals(1, local.stopCalls)
        val request = server.takeRequest()
        assertEquals("Bearer test-secret", request.getHeader("Authorization"))
        assertEquals("cloud-model", JSONObject(request.body.readUtf8()).getString("model"))
    }

    @Test fun cloudInputCapabilitiesAreOptInAndPassedToTheRequestEncoder() = runBlocking {
        prefs.edit().putBoolean(AiOptionsActivity.KEY_LOCAL_MODEL_ENABLED, false)
            .putString(AiOptionsActivity.KEY_API_URL, server.url("/v1/chat/completions").toString())
            .putString(AiOptionsActivity.KEY_API_KEY, "test-secret")
            .putString(AiOptionsActivity.KEY_MODEL_NAME, "cloud-model").commit()
        val image = LlmMessage("user", "review", attachments = listOf(
            LlmAttachment("photo.png", "image/png", byteArrayOf(1, 2, 3)),
        ))
        val defaultClient = ModelProvider(prefs, local).createClient()
        val rejected = runCatching { defaultClient.completeConversation("system", listOf(image), 5_000) }.exceptionOrNull()
        assertTrue(rejected is LlmException && rejected.kind == LlmException.Kind.ATTACHMENT)
        assertEquals(0, server.requestCount)

        ModelCapabilitiesStore(prefs).save(ProviderCapabilities(imageInput = true))
        server.enqueue(MockResponse().setBody("""{"choices":[{"message":{"content":"ok"}}]}"""))
        val optedIn = ModelProvider(prefs, local).createClient()
        assertEquals("ok", optedIn.completeConversation("system", listOf(image), 5_000))
        val content = JSONObject(server.takeRequest().body.readUtf8()).getJSONArray("messages")
            .getJSONObject(1).getJSONArray("content")
        assertEquals("image_url", content.getJSONObject(1).getString("type"))
    }

    @Test fun overridesStaySeparateFromCatalogAndExpireWhenIdentityChanges() {
        prefs.edit().putString(AiOptionsActivity.KEY_API_URL, "https://provider.example/v1")
            .putString(AiOptionsActivity.KEY_MODEL_NAME, "primary")
            .putString(ModelCredentials.IDENTITY, "profile-one").commit()
        val store = ModelCapabilitiesStore(prefs)
        val detected = ProviderCapabilities(imageInput = true, fileInput = true, toolCalling = false,
            streaming = false, dialect = ChatDialect.LEGACY, contextTokens = 8192, outputTokens = 512)
        val selected = detected.copy(imageInput = false, fileInput = false, toolCalling = true)
        store.save(selected, detected, setOf("tools", "streaming"))
        assertEquals(setOf("tools", "streaming"), store.overrides())
        assertEquals(detected, store.detected())
        assertEquals(selected, store.resolve())
        prefs.edit().putString(AiOptionsActivity.KEY_MODEL_NAME, "other").commit()
        assertEquals(ProviderCapabilities.TEXT_ONLY, store.resolve())
        assertEquals(null, store.detected())
        assertEquals(null, store.overrides())
        prefs.edit().putString(AiOptionsActivity.KEY_MODEL_NAME, "primary")
            .putString(ModelCredentials.IDENTITY, "profile-two").commit()
        assertEquals(ProviderCapabilities.TEXT_ONLY, store.resolve())
        assertEquals(null, store.detected())
        store.save(ProviderCapabilities())
        assertEquals(null, store.detected())
    }

    @Test fun explicitTaskHonorsItsOwnWireOptionsWithoutInheritingMediaAccess() = runBlocking {
        prefs.edit().putString(AiOptionsActivity.KEY_API_URL, server.url("/v1").toString())
            .putString(AiOptionsActivity.KEY_API_KEY, "test-secret")
            .putString(AiOptionsActivity.KEY_MODEL_NAME, "primary").commit()
        ModelCapabilitiesStore(prefs).save(ProviderCapabilities(imageInput = true, streaming = true))
        val binding = ModelBindingStore(prefs)
        val nested = ProviderCapabilities(imageInput = true, streaming = false,
            dialect = ChatDialect.REASONING, contextTokens = 8192, outputTokens = 512)
        assertTrue(binding.bind("analysis", "secondary", binding.fingerprint(), nested))
        assertEquals(nested.copy(imageInput = false), binding.capabilities("analysis", prefs.all))
        server.enqueue(MockResponse().setBody("""{"choices":[{"message":{"content":"ok"}}]}"""))
        assertEquals("ok", ModelProvider(prefs, local).createClient("analysis").complete("s", "u", 5_000))
        val body = JSONObject(server.takeRequest().body.readUtf8())
        assertEquals(false, body.getBoolean("stream"))
        assertEquals(512, body.getInt("max_completion_tokens"))
        assertTrue(!body.has("temperature"))
        binding.clear("analysis")
        assertEquals(ProviderCapabilities.TEXT_ONLY, binding.capabilities("analysis", prefs.all))
    }

    @Test fun localProviderUsesPluginAndConfiguredPortThroughSameClientContract() = runBlocking {
        prefs.edit().putBoolean(AiOptionsActivity.KEY_LOCAL_MODEL_ENABLED, true)
            .putString(AiOptionsActivity.KEY_LOCAL_MODEL_PORT, "23456").commit()
        server.enqueue(MockResponse().setBody("""{"choices":[{"message":{"content":"local result"}}]}"""))
        val client = ModelProvider(prefs, local).createClient()
        assertEquals("local result", client.complete("same system", "same full prompt", 5_000))
        assertEquals(listOf(23456), local.startedPorts)
        val request = server.takeRequest()
        assertEquals("Bearer sk-local", request.getHeader("Authorization"))
        assertEquals("plugin.test", JSONObject(request.body.readUtf8()).getString("model"))
    }

    @Test fun localWithoutPluginFailsClosedAndDoesNotStartServer() {
        prefs.edit().putBoolean(AiOptionsActivity.KEY_LOCAL_MODEL_ENABLED, true).commit()
        local.pluginId = null
        assertThrows(LlmException::class.java) { ModelProvider(prefs, local).createClient() }
        assertTrue(local.startedPorts.isEmpty())
    }

    @Test fun explicitTaskModelUsesTheConfiguredProviderWithoutChangingPrimarySelection() = runBlocking {
        prefs.edit().putBoolean(AiOptionsActivity.KEY_LOCAL_MODEL_ENABLED, false)
            .putString(AiOptionsActivity.KEY_API_URL, server.url("/v1/chat/completions").toString())
            .putString(AiOptionsActivity.KEY_API_KEY, "test-secret")
            .putString(AiOptionsActivity.KEY_MODEL_NAME, "primary-model")
            .putString(ModelCredentials.IDENTITY, "configuration-1").commit()
        val binding = ModelBindingStore(prefs)
        assertTrue(binding.bind("analysis", "task-model", binding.fingerprint()))
        server.enqueue(MockResponse().setBody("""{"choices":[{"message":{"content":"ok"}}]}"""))
        assertEquals("ok", ModelProvider(prefs, local).createClient("analysis").complete("s", "u", 5_000))
        val request = server.takeRequest()
        assertEquals("task-model", JSONObject(request.body.readUtf8()).getString("model"))
        assertEquals(ModelBindingStore.Source.EXPLICIT, binding.selection("analysis").source)
    }

    @Test fun staleTaskBindingFailsClosedWhenEndpointConfigurationChanges() {
        prefs.edit().putBoolean(AiOptionsActivity.KEY_LOCAL_MODEL_ENABLED, false)
            .putString(AiOptionsActivity.KEY_API_URL, "https://one.example/v1/chat/completions")
            .putString(AiOptionsActivity.KEY_API_KEY, "test-secret")
            .putString(AiOptionsActivity.KEY_MODEL_NAME, "primary-model")
            .putString(ModelCredentials.IDENTITY, "configuration-1").commit()
        val binding = ModelBindingStore(prefs)
        assertTrue(binding.bind("analysis", "task-model", binding.fingerprint()))
        prefs.edit().putString(AiOptionsActivity.KEY_API_URL, "https://two.example/v1/chat/completions").commit()
        val error = assertThrows(LlmException::class.java) { ModelProvider(prefs, local).createClient("analysis") }
        assertEquals(LlmException.Kind.CONFIGURATION, error.kind)
        assertEquals(0, server.requestCount)
    }

    @Test fun providerNotFoundInvalidatesOnlyTheMatchingExplicitTaskBinding() = runBlocking {
        prefs.edit().putBoolean(AiOptionsActivity.KEY_LOCAL_MODEL_ENABLED, false)
            .putString(AiOptionsActivity.KEY_API_URL, server.url("/v1/chat/completions").toString())
            .putString(AiOptionsActivity.KEY_API_KEY, "test-secret")
            .putString(AiOptionsActivity.KEY_MODEL_NAME, "primary-model")
            .putString(ModelCredentials.IDENTITY, "configuration-1").commit()
        val binding = ModelBindingStore(prefs)
        assertTrue(binding.bind("analysis", "missing-model", binding.fingerprint()))
        server.enqueue(MockResponse().setResponseCode(404).setBody("""{"error":"missing"}"""))
        val error = runCatching { ModelProvider(prefs, local).createClient("analysis").complete("s", "u", 5_000) }
            .exceptionOrNull()
        assertTrue(error is LlmException && error.kind == LlmException.Kind.CONFIGURATION)
        assertEquals(ModelBindingStore.Source.INVALID, binding.selection("analysis").source)
        assertEquals("primary-model", binding.selection("document").model)
    }

    @Test fun eachMissingCloudSettingHasASeparateSanitizedError() {
        val settings = linkedMapOf(
            AiOptionsActivity.KEY_API_URL to "https://provider.example/v1/chat/completions",
            AiOptionsActivity.KEY_API_KEY to "sensitive-test-key",
            AiOptionsActivity.KEY_MODEL_NAME to "model-x",
        )
        settings.keys.forEach { missing ->
            val editor = prefs.edit().clear().putBoolean(AiOptionsActivity.KEY_LOCAL_MODEL_ENABLED, false)
            settings.filterKeys { it != missing }.forEach { (key, value) -> editor.putString(key, value) }
            editor.commit()
            val failure = assertThrows(LlmException::class.java) { ModelProvider(prefs, local).createClient() }
            assertEquals("云端 API 缺少配置：$missing", failure.message)
            assertTrue(!failure.message.orEmpty().contains("sensitive-test-key"))
        }
    }

    private class FakeLocalRuntime(private val server: MockWebServer) : LocalRuntime {
        var pluginId: String? = "plugin.test"
        var stopCalls = 0
        val startedPorts = mutableListOf<Int>()
        override fun currentPluginId() = pluginId
        override fun start(port: Int): Boolean { startedPorts += port; return true }
        override fun stop() { stopCalls++ }
        override fun endpoint(port: Int) = server.url("/v1/chat/completions").toString()
    }
}
