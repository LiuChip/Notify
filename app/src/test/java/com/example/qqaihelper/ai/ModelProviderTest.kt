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
