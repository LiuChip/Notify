package com.example.qqaihelper.ai

import android.content.Context
import com.example.qqaihelper.AiOptionsActivity
import com.example.qqaihelper.localllm.LocalLlmManager
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Call
import okhttp3.EventListener
import okhttp3.OkHttpClient
import okhttp3.Response
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.IOException
import java.net.ConnectException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.TimeUnit

/**
 * 任务 9：OpenAI 兼容 LlmClient 传输层（无真网，MockWebServer 4.12.0 与 OkHttp 4.12.0 对齐）。
 *
 * 行为契约：
 * - POST 到配置的 chat/completions 端点，载荷 model + messages[system,user] + temperature，
 *   Authorization: Bearer <key>，超时作用于整个调用（callTimeout）；
 * - 成功返回 choices[0].message.content；
 * - HTTP 401/500、超时、网络失败、空 choices、非 JSON 响应全部抛受控 LlmException（不崩溃），
 *   且异常消息不泄露密钥（REVIEW：密钥日志不打印 key）。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class OpenAiCompatibleClientTest {

    private lateinit var server: MockWebServer

    private companion object {
        const val API_KEY = "sk-test-key-123"
        const val MODEL = "gpt-4o-mini"
        const val SYSTEM = "你是日程助手，只输出决策 JSON。"
        const val USER = "用户说：明天三点开会"
    }

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test fun slowFirstTokenUsesTheRequestedCallBudget() = runBlocking {
        val base = OkHttpClient.Builder().readTimeout(80, TimeUnit.MILLISECONDS).build()
        server.enqueue(MockResponse().setHeadersDelay(300, TimeUnit.MILLISECONDS)
            .setBody("""{"choices":[{"message":{"content":"ready"}}]}"""))
        val client = OpenAiCompatibleClient(endpoint(), API_KEY, MODEL, base)
        assertEquals("ready", client.complete(SYSTEM, USER, 3_000))
    }

    private fun endpoint(): String = server.url("/v1/chat/completions").toString()

    private fun runClient(timeoutMs: Long = 5000): String =
        runBlocking { OpenAiCompatibleClient(endpoint(), API_KEY, MODEL).complete(SYSTEM, USER, timeoutMs) }

    private fun cannedBody(content: String): String =
        """
        {
          "id": "chatcmpl-1",
          "object": "chat.completion",
          "created": 1700000000,
          "choices": [
            {
              "index": 0,
              "message": {"role": "assistant", "content": $content},
              "finish_reason": "stop"
            }
          ],
          "usage": {"prompt_tokens": 10, "completion_tokens": 5, "total_tokens": 15}
        }
        """.trimIndent()

    private fun contentJsonLiteral(text: String): String =
        "\"" + text.replace("\\", "\\\\").replace("\"", "\\\"") + "\""

    private fun assertLlmException(timeoutMs: Long = 5000, messagePart: String? = null) {
        try {
            runClient(timeoutMs)
            fail("应当抛 LlmException，但调用成功了")
        } catch (expected: LlmException) {
            if (messagePart != null) {
                assertTrue(
                    "LlmException 消息应包含 '$messagePart'，实际: ${expected.message}",
                    expected.message?.contains(messagePart) == true
                )
            }
            // 密钥绝不出现在失败消息里。
            assertTrue(
                "LlmException 消息不得泄露密钥，实际: ${expected.message}",
                expected.message?.contains(API_KEY) != true
            )
        }
    }

    // ---------- 成功路径 ----------

    @Test
    fun postsCorrectPathHeadersAndOpenAiPayload() {
        server.enqueue(
            MockResponse().setBody(cannedBody(contentJsonLiteral("""{"action":"ignore"}"""))).setResponseCode(200)
        )

        val content = runClient()

        assertEquals("""{"action":"ignore"}""", content)

        val recorded: RecordedRequest = server.takeRequest()
        assertEquals("/v1/chat/completions", recorded.path)
        assertEquals("Bearer $API_KEY", recorded.getHeader("Authorization"))
        val contentType = recorded.getHeader("Content-Type") ?: ""
        assertTrue("Content-Type 应为 JSON，实际: $contentType", contentType.contains("application/json"))

        val body = JSONObject(recorded.body.readUtf8())
        assertEquals(MODEL, body.getString("model"))
        val messages = body.getJSONArray("messages")
        assertEquals(2, messages.length())
        val systemMessage = messages.getJSONObject(0)
        assertEquals("system", systemMessage.getString("role"))
        assertEquals(SYSTEM, systemMessage.getString("content"))
        val userMessage = messages.getJSONObject(1)
        assertEquals("user", userMessage.getString("role"))
        assertEquals(USER, userMessage.getString("content"))
        assertEquals(0.3, body.getDouble("temperature"), 1e-9)
    }

    @Test
    fun returnsOnlyContentFromFullOpenAiResponseEnvelope() {
        server.enqueue(MockResponse().setBody(cannedBody(contentJsonLiteral("决策文本"))))

        val content = runBlocking {
            OpenAiCompatibleClient(endpoint(), API_KEY, MODEL).complete(SYSTEM, USER, 5000)
        }

        assertEquals("决策文本", content)
    }

    @Test
    fun factoryBuildsCloudClientFromStoredPreferencesConfig() {
        server.enqueue(MockResponse().setBody(cannedBody(contentJsonLiteral("工厂产物"))))

        val app = RuntimeEnvironment.getApplication()
        val prefs = app.getSharedPreferences(AiOptionsActivity.PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit()
            .putBoolean(AiOptionsActivity.KEY_LOCAL_MODEL_ENABLED, false)
            .putString(AiOptionsActivity.KEY_API_URL, endpoint())
            .putString(AiOptionsActivity.KEY_API_KEY, "sk-pref-key")
            .putString(AiOptionsActivity.KEY_MODEL_NAME, "pref-model")
            .commit()

        val fromPrefs = OpenAiCompatibleClient.from(app)
        val content = runBlocking { fromPrefs.complete(SYSTEM, USER, 5000) }

        assertEquals("工厂产物", content)
        val recorded = server.takeRequest()
        assertEquals("Bearer sk-pref-key", recorded.getHeader("Authorization"))
        assertEquals("pref-model", JSONObject(recorded.body.readUtf8()).getString("model"))
    }

    @Test
    fun cloudFactoryStopsTheLocalListener() {
        val app = RuntimeEnvironment.getApplication()
        val loopback = InetAddress.getByName("127.0.0.1")
        val port = ServerSocket(0, 1, loopback).use { it.localPort }
        val prefs = app.getSharedPreferences(AiOptionsActivity.PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit().clear()
            .putBoolean(AiOptionsActivity.KEY_LOCAL_MODEL_ENABLED, false)
            .putString(AiOptionsActivity.KEY_API_URL, endpoint())
            .putString(AiOptionsActivity.KEY_API_KEY, API_KEY)
            .putString(AiOptionsActivity.KEY_MODEL_NAME, MODEL)
            .commit()
        try {
            assertTrue(LocalLlmManager.startServer(app, port))
            Socket(loopback, port).use { assertTrue(it.isConnected) }

            OpenAiCompatibleClient.from(app)

            try {
                Socket(loopback, port).use { fail("Local listener still accepts connections") }
            } catch (_: ConnectException) {
                // The listener was closed.
            }
        } finally {
            LocalLlmManager.stopServer()
        }
    }

    @Test
    fun destroyingNotificationListenerKeepsSharedLocalServerRunning() {
        val app = RuntimeEnvironment.getApplication()
        val loopback = InetAddress.getByName("127.0.0.1")
        val port = ServerSocket(0, 1, loopback).use { it.localPort }
        val listener = org.robolectric.Robolectric
            .buildService(com.example.qqaihelper.QQNotificationListener::class.java).create()
        try {
            assertTrue(LocalLlmManager.startServer(app, port))
            listener.destroy()
            Socket(loopback, port).use { assertTrue(it.isConnected) }
        } finally {
            LocalLlmManager.stopServer()
        }
    }

    @Test
    fun localServerRebindsWhenConfiguredPortChanges() {
        val app = RuntimeEnvironment.getApplication()
        val loopback = InetAddress.getByName("127.0.0.1")
        val (firstPort, secondPort) = ServerSocket(0, 1, loopback).use { first ->
            ServerSocket(0, 1, loopback).use { second -> first.localPort to second.localPort }
        }
        try {
            assertTrue(LocalLlmManager.startServer(app, firstPort))
            Socket(loopback, firstPort).use { assertTrue(it.isConnected) }
            ServerSocket(secondPort, 1, loopback).use {
                assertFalse(LocalLlmManager.startServer(app, secondPort))
                Socket(loopback, firstPort).use { assertTrue(it.isConnected) }
            }
            assertTrue(LocalLlmManager.startServer(app, secondPort))
            Socket(loopback, secondPort).use { assertTrue(it.isConnected) }
            assertThrows(ConnectException::class.java) {
                Socket(loopback, firstPort).use { }
            }
        } finally {
            LocalLlmManager.stopServer()
        }
    }

    @Test
    fun factoryReportsOnlyTheMissingCloudSetting() {
        val app = RuntimeEnvironment.getApplication()
        val prefs = app.getSharedPreferences(AiOptionsActivity.PREFS_NAME, Context.MODE_PRIVATE)
        val settings = mapOf(
            AiOptionsActivity.KEY_API_URL to endpoint(),
            AiOptionsActivity.KEY_API_KEY to API_KEY,
            AiOptionsActivity.KEY_MODEL_NAME to MODEL,
        )

        for (missing in settings.keys) {
            val editor = prefs.edit().clear()
            settings.filterKeys { it != missing }.forEach { (key, value) -> editor.putString(key, value) }
            editor.commit()
            try {
                OpenAiCompatibleClient.from(app)
                fail("Expected a missing-setting error for $missing")
            } catch (expected: LlmException) {
                assertEquals("云端 API 缺少配置：$missing", expected.message)
            }
        }
    }

    // ---------- 失败路径（受控 LlmException） ----------

    @Test
    fun malformedEndpointSurfacesSanitizedLlmException() {
        val malformedEndpoint = "ftp://user:$API_KEY@example.test/v1/chat/completions"

        val error = assertThrows(LlmException::class.java) {
            runBlocking {
                OpenAiCompatibleClient(malformedEndpoint, API_KEY, MODEL).complete(SYSTEM, USER, 5000)
            }
        }

        assertEquals("LLM 端点 URL 无效", error.message)
        assertFalse(error.stackTraceToString().contains(API_KEY))
    }

    @Test
    fun http401SurfacesLlmException() {
        server.enqueue(MockResponse().setResponseCode(401).setBody("""{"error": "bad key"}"""))
        assertLlmException(messagePart = "401")
    }

    @Test
    fun http401DoesNotExposeProviderErrorBody() {
        // The provider can echo credentials and the user's schedule text.
        server.enqueue(
            MockResponse().setResponseCode(401)
                .setBody("""{"error": "Incorrect API key provided: $API_KEY; input: $USER"}""")
        )
        try {
            runClient()
            fail("应当抛 LlmException，但调用成功了")
        } catch (expected: LlmException) {
            assertEquals("LLM HTTP 401", expected.message)
        }
    }

    @Test
    fun http500SurfacesLlmException() {
        server.enqueue(MockResponse().setResponseCode(500).setBody("internal error"))
        assertLlmException(messagePart = "500")
    }

    @Test
    fun timeoutSurfacesLlmExceptionBeforeDelayedServerResponds() {
        server.dispatcher = object : okhttp3.mockwebserver.Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse =
                MockResponse().setBody("late").setBodyDelay(1500, TimeUnit.MILLISECONDS)
        }

        val startedAt = System.nanoTime()
        try {
            runClient(timeoutMs = 300)
            fail("超时应当抛 LlmException，但调用成功了")
        } catch (expected: LlmException) {
            assertTrue("超时消息应可读，实际: ${expected.message}", expected.message != null)
        }
        val elapsedMs = (System.nanoTime() - startedAt) / 1_000_000
        assertTrue(
            "callTimeout 应在服务端 1500ms 延迟前提前失败，实际耗时 ${elapsedMs}ms",
            elapsedMs < 1400
        )
    }

    @Test
    fun cancellingCoroutineAbortsCallWhileReadingDelayedBody() {
        server.enqueue(
            MockResponse().setBody(cannedBody(contentJsonLiteral("late")))
                // Keep the body delayed past the assertion deadline, but shorter than MockWebServer's shutdown wait.
                .setBodyDelay(3, TimeUnit.SECONDS)
        )
        val responseHeadersReceived = CompletableDeferred<Unit>()
        val callFailedWithCancellation = CompletableDeferred<Boolean>()
        val client = OkHttpClient.Builder().eventListener(object : EventListener() {
            override fun responseHeadersEnd(call: Call, response: Response) {
                responseHeadersReceived.complete(Unit)
            }

            override fun callFailed(call: Call, ioe: IOException) {
                callFailedWithCancellation.complete(call.isCanceled())
            }
        }).build()

        runBlocking {
            val request = launch {
                OpenAiCompatibleClient(endpoint(), API_KEY, MODEL, client)
                    .complete(SYSTEM, USER, timeoutMs = 10_000)
            }
            withTimeout(5_000) { responseHeadersReceived.await() }

            request.cancel()
            val completedPromptly = withTimeoutOrNull(1_500) {
                request.join()
                true
            }
            assertEquals("Cancellation should release the caller before the delayed body arrives", true, completedPromptly)
            assertTrue(withTimeout(1_500) { callFailedWithCancellation.await() })
        }
    }

    @Test
    fun emptyChoicesSurfacesLlmException() {
        server.enqueue(MockResponse().setBody("""{"choices": []}"""))
        assertLlmException(messagePart = "choices")
    }

    @Test
    fun malformedResponseBodySurfacesLlmException() {
        server.enqueue(MockResponse().setBody("not-json at all"))
        assertLlmException()
    }

    @Test
    fun networkFailureSurfacesLlmException() {
        val deadEndpoint = endpoint()
        server.shutdown()

        try {
            runBlocking {
                OpenAiCompatibleClient(deadEndpoint, API_KEY, MODEL).complete(SYSTEM, USER, 5000)
            }
            fail("网络不可达应当抛 LlmException，但调用成功了")
        } catch (expected: LlmException) {
            assertNotNull(expected.message)
        }
    }

    @Test
    fun missingContentInMessageSurfacesLlmException() {
        server.enqueue(
            MockResponse().setBody("""{"choices": [{"message": {"role": "assistant"}}]}""")
        )
        assertLlmException()
    }
}
