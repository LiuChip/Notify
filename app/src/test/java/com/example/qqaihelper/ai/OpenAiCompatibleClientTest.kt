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
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 任务 9：OpenAI 兼容 LlmClient 传输层（无真网，MockWebServer 4.12.0 与 OkHttp 4.12.0 对齐）。
 *
 * 行为契约：
 * - POST 到配置的 chat/completions 端点，载荷 model + messages[system,user] + temperature，
 *   Authorization: Bearer <key>；首输出超时不限制首输出后的流式生成；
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

    @Test fun fragmentedCallsAreAssembledByIndexAndReplayedWithMatchingResults() = runBlocking {
        server.enqueue(MockResponse().setHeader("Content-Type", "text/event-stream").setBody("""
            data: {"choices":[{"delta":{"tool_calls":[{"index":0,"id":"a","type":"function","function":{"name":"create_","arguments":"{"}},{"index":1,"id":"b","function":{"name":"other","arguments":"{}"}}]}}]}

            data: {"choices":[{"delta":{"tool_calls":[{"index":0,"id":"1","function":{"name":"schedule","arguments":"}"}}]},"finish_reason":"tool_calls"}]}

            data: [DONE]

        """.trimIndent()))
        val client = OpenAiCompatibleClient(endpoint(), API_KEY, MODEL)
        val tools = listOf(com.example.qqaihelper.agent.ToolDescription("create_schedule", """{"type":"object"}""", "新增"))
        val history = listOf(LlmMessage("user", USER))
        val first = client.completeAgent(SYSTEM, history, tools, 3000)
        assertEquals(listOf(ToolCall("a1", "create_schedule", "{}"), ToolCall("b", "other", "{}")), first.toolCalls)
        val sent = JSONObject(server.takeRequest().body.readUtf8())
        assertEquals("auto", sent.getString("tool_choice"))
        val schema = sent.getJSONArray("tools").getJSONObject(0).getJSONObject("function")
        assertEquals("object", schema.getJSONObject("parameters").getString("type"))
        server.enqueue(MockResponse().setBody(cannedBody(contentJsonLiteral("done"))))
        val results = first.toolCalls.map { LlmMessage("tool", "{}", toolCallId = it.id) }
        assertEquals("done", client.completeAgent(SYSTEM, history + first + results, tools, 3000).content)
        val messages = JSONObject(server.takeRequest().body.readUtf8()).getJSONArray("messages")
        assertEquals("a1", messages.getJSONObject(2).getJSONArray("tool_calls").getJSONObject(0).getString("id"))
        assertEquals("tool", messages.getJSONObject(3).getString("role"))
        assertEquals("a1", messages.getJSONObject(3).getString("tool_call_id"))
        assertEquals("b", messages.getJSONObject(4).getString("tool_call_id"))
    }

    @Test fun firstToolDeltaStopsTheFirstOutputTimerWhileArgumentsAreStillStreaming() = runBlocking {
        // MockWebServer throttles the request as well. Keep the first chunk bigger than
        // the entire request so only the gap between the two response events is delayed.
        val first = ":" + " ".repeat(2048) + "\n\n" +
            """data: {"choices":[{"delta":{"tool_calls":[{"index":0,"id":"slow","function":{"name":"create_schedule","arguments":"{"}}]}}]}""" + "\n\n"
        val rest = """data: {"choices":[{"delta":{"tool_calls":[{"index":0,"function":{"arguments":"}"}}]},"finish_reason":"tool_calls"}]}""" + "\n\ndata: [DONE]\n\n"
        server.enqueue(MockResponse().setHeader("Content-Type", "text/event-stream").setBody(first + rest)
            .throttleBody(first.length.toLong(), 900, TimeUnit.MILLISECONDS))
        val tools = listOf(com.example.qqaihelper.agent.ToolDescription("create_schedule", "{}", "新增"))
        val result = OpenAiCompatibleClient(endpoint(), API_KEY, MODEL)
            .completeAgent(SYSTEM, listOf(LlmMessage("user", USER)), tools, 450)
        assertEquals(ToolCall("slow", "create_schedule", "{}"), result.toolCalls.single())
    }

    @Test fun nonStreamingToolOnlyReplyIsValidButTruncatedToolBatchIsNot() = runBlocking {
        val call = """{"id":"call","type":"function","function":{"name":"create_schedule","arguments":"{}"}}"""
        server.enqueue(MockResponse().setBody("""{"choices":[{"message":{"content":null,"tool_calls":[$call]}}]}"""))
        val client = OpenAiCompatibleClient(endpoint(), API_KEY, MODEL)
        val history = listOf(LlmMessage("user", USER))
        val tools = listOf(com.example.qqaihelper.agent.ToolDescription("create_schedule", "{}", "新增"))
        assertEquals("call", client.completeAgent(SYSTEM, history, tools, 3000).toolCalls.single().id)
        for (end in listOf("", """data: {"choices":[{"delta":{},"finish_reason":"length"}]}""" + "\n\ndata: [DONE]\n\n")) {
            server.enqueue(MockResponse().setHeader("Content-Type", "text/event-stream")
                .setBody("""data: {"choices":[{"delta":{"tool_calls":[$call]}}]}""" + "\n\n" + end))
            val error = runCatching { client.completeAgent(SYSTEM, history, tools, 3000) }.exceptionOrNull()
            assertTrue(error is LlmException)
        }
    }

    @Test fun modelListingAndChatUseSiblingResourcesForVersionBaseUrls() = runBlocking {
        val base = server.url("/gateway/v1/?tenant=x").toString()
        server.enqueue(MockResponse().setBody("""{"data":[{"id":"test"}]}"""))
        server.enqueue(MockResponse().setBody(cannedBody(contentJsonLiteral("ready"))))
        OpenAiModelCatalogClient().testConnection(base, API_KEY)
        assertEquals("/gateway/v1/models?tenant=x", server.takeRequest().path)
        assertEquals("ready", OpenAiCompatibleClient(base, API_KEY, MODEL).complete(SYSTEM, USER, 3_000))
        assertEquals("/gateway/v1/chat/completions?tenant=x", server.takeRequest().path)
    }

    @Test fun chatResolvesBaseButDoesNotRewriteExplicitOrCustomEndpoints() = runBlocking {
        mapOf(
            "/v1" to "/v1/chat/completions",
            "/" to "/chat/completions",
            "/v1/chat/completions?tenant=x" to "/v1/chat/completions?tenant=x",
            "/proxy/custom-inference?tenant=x" to "/proxy/custom-inference?tenant=x",
        ).forEach { (input, expected) ->
            server.enqueue(MockResponse().setBody(cannedBody(contentJsonLiteral("ready"))))
            val client = OpenAiCompatibleClient(server.url(input).toString(), API_KEY, MODEL)
            client.completeConversation(SYSTEM, listOf(LlmMessage("user", USER)), 3_000)
            assertEquals(expected, server.takeRequest().path)
        }
    }

    @Test fun slowFirstTokenUsesTheRequestedCallBudget() = runBlocking {
        val base = OkHttpClient.Builder().readTimeout(80, TimeUnit.MILLISECONDS).build()
        server.enqueue(MockResponse().setHeadersDelay(300, TimeUnit.MILLISECONDS)
            .setBody("""{"choices":[{"message":{"content":"ready"}}]}"""))
        val client = OpenAiCompatibleClient(endpoint(), API_KEY, MODEL, base)
        assertEquals("ready", client.complete(SYSTEM, USER, 3_000))
    }

    @Test fun idleBudgetStartsAfterReasoningAndIgnoresSseComments() {
        val first = """data: {"choices":[{"delta":{"reasoning_content":"thinking"}}]}""" + "\n\n"
        val heartbeat = ":" + " ".repeat(1021) + "\n\n"
        val body = first + heartbeat.repeat(12) + "data: [DONE]\n\n"
        server.enqueue(MockResponse().setHeader("Content-Type", "text/event-stream")
            .setBody(body).throttleBody(1024, 100, TimeUnit.MILLISECONDS))
        val client = OpenAiCompatibleClient(endpoint(), API_KEY, MODEL,
            limits = ChatTransportLimits(idleMs = 320, totalMs = 5000))
        val thinking = AtomicBoolean()
        val failure = assertThrows(LlmException::class.java) {
            runBlocking {
                client.completeConversation(SYSTEM, listOf(LlmMessage("user", USER)), 3000, onThinking = { thinking.set(true) })
            }
        }
        assertTrue(thinking.get())
        assertEquals(LlmException.Kind.TIMEOUT, failure.kind)
        assertEquals(LlmException.TimeoutStage.IDLE, failure.timeoutStage)
    }

    @Test fun totalDeadlineStopsEvenAStreamWithContinuingProgress() {
        val frame = """data: {"choices":[{"delta":{"content":"x"}}]}""" + "\n\n"
        val body = (frame + ":" + " ".repeat(1021 - frame.length) + "\n\n").repeat(24)
        server.enqueue(MockResponse().setHeader("Content-Type", "text/event-stream")
            .setBody(body + "data: [DONE]\n\n").throttleBody(1024, 100, TimeUnit.MILLISECONDS))
        val client = OpenAiCompatibleClient(endpoint(), API_KEY, MODEL,
            limits = ChatTransportLimits(idleMs = 1500, totalMs = 800))
        val output = StringBuffer()
        val failure = assertThrows(LlmException::class.java) {
            runBlocking {
                client.completeConversation(SYSTEM, listOf(LlmMessage("user", USER)), 3000, onContent = { output.append(it) })
            }
        }
        assertTrue(output.length >= 2)
        assertEquals(LlmException.TimeoutStage.TOTAL, failure.timeoutStage)
    }

    @Test fun connectionTimeoutUsesItsOwnLimitAndIsSanitized() {
        val base = OkHttpClient.Builder().addInterceptor {
            assertEquals(700, it.connectTimeoutMillis())
            throw java.net.SocketTimeoutException(API_KEY)
        }.build()
        val client = OpenAiCompatibleClient(endpoint(), API_KEY, MODEL, base, limits = ChatTransportLimits(connectMs = 700))
        val failure = assertThrows(LlmException::class.java) { runBlocking { client.complete(SYSTEM, USER, 3000) } }
        assertEquals(LlmException.TimeoutStage.CONNECTION, failure.timeoutStage)
        assertFalse(failure.message.orEmpty().contains(API_KEY))
    }

    @Test fun partialStreamsAndProviderErrorsCannotReturnSuccessfulText() {
        val start = """data: {"choices":[{"delta":{"content":"partial"}}]}""" + "\n\n"
        val done = "data: [DONE]\n\n"
        for (tail in listOf("", """data: {"error":{"message":"$API_KEY"}}""" + "\n\n" + done,
            """data: {"choices":[{"finish_reason":"length"}]}""" + "\n\n" + done)) {
            server.enqueue(MockResponse().setHeader("Content-Type", "text/event-stream").setBody(start + tail))
            assertLlmException()
        }
        server.enqueue(MockResponse().setBody("""{"choices":[{"message":{"content":"partial"},"finish_reason":"length"}]}"""))
        assertLlmException()
        server.enqueue(MockResponse().setHeader("Content-Type", "text/event-stream")
            .setBody(start + """data: {"choices":[{"finish_reason":"stop"}]}""" + "\n\n"))
        assertEquals("partial", runClient())
    }

    @Test fun trimmingHistoryKeepsCurrentToolExchangeWholeAndUsesActualWireBytes() = runBlocking {
        val call = ToolCall("call", "query", "{}")
        val current = listOf(LlmMessage("user", "当前问题"), LlmMessage("assistant", "", listOf(call)),
            LlmMessage("tool", "工具结果", toolCallId = "call"))
        val old = listOf(LlmMessage("user", "旧内容".repeat(500)), LlmMessage("assistant", "old"))
        val tools = listOf(com.example.qqaihelper.agent.ToolDescription("query", "{}", "查询"))
        suspend fun send(history: List<LlmMessage>, bytes: Long) {
            OpenAiCompatibleClient(endpoint(), API_KEY, MODEL, limits = ChatTransportLimits(requestBytes = bytes))
                .completeAgent(SYSTEM, history, tools, 3000)
        }
        server.enqueue(MockResponse().setBody(cannedBody(contentJsonLiteral("first"))))
        send(current, 2048)
        val expected = server.takeRequest().body.readByteString()
        server.enqueue(MockResponse().setBody(cannedBody(contentJsonLiteral("second"))))
        send(old + current, expected.size.toLong())
        assertEquals(expected, server.takeRequest().body.readByteString())
        val error = runCatching { send(old + current, expected.size.toLong() - 1) }.exceptionOrNull()
        assertEquals(LlmException.Kind.LIMIT, (error as LlmException).kind)
        assertEquals(2, server.requestCount)
    }

    @Test fun interactiveChatNeverSilentlyDropsOldMessagesToFitWireOrContextLimit() = runBlocking {
        val messages = listOf(LlmMessage("user", "old".repeat(1200)),
            LlmMessage("assistant", "first reply"), LlmMessage("user", USER))
        for (client in listOf(
            OpenAiCompatibleClient(endpoint(), API_KEY, MODEL, callPurpose = "agent_chat",
                limits = ChatTransportLimits(requestBytes = 1024)),
            OpenAiCompatibleClient(endpoint(), API_KEY, MODEL, callPurpose = "agent_chat",
                capabilities = ProviderCapabilities(contextTokens = 1024)),
        )) {
            val failure = runCatching { client.completeConversation(SYSTEM, messages, 1000) }.exceptionOrNull()
            assertEquals(LlmException.Kind.LIMIT, (failure as LlmException).kind)
            assertTrue(failure.contextOverflow)
        }
        assertEquals(0, server.requestCount)
    }

    @Test fun unsupportedProtocolTextOrToolHistoryIsRejectedBeforeSending() = runBlocking {
        val user = LlmMessage("user", USER)
        val tools = listOf(com.example.qqaihelper.agent.ToolDescription("query", "{}", "查询"))
        val noTools = ProviderCapabilities(toolCalling = false)
        suspend fun rejected(profile: ProviderCapabilities, history: List<LlmMessage>, offerTools: Boolean = false) {
            val client = OpenAiCompatibleClient(endpoint(), API_KEY, MODEL, capabilities = profile)
            val error = runCatching {
                client.completeAgent(SYSTEM, history, if (offerTools) tools else emptyList(), 3000)
            }.exceptionOrNull() as LlmException
            assertEquals(LlmException.Kind.CAPABILITY, error.kind)
            assertFalse(error.message.orEmpty().contains(USER))
            assertFalse(error.message.orEmpty().contains(API_KEY))
        }
        rejected(ProviderCapabilities(dialect = ChatDialect.UNSUPPORTED), listOf(user))
        rejected(ProviderCapabilities(textInput = false), listOf(user))
        rejected(noTools, listOf(user), offerTools = true)
        val call = LlmMessage("assistant", "", listOf(ToolCall("id", "query", "{}")))
        rejected(noTools, listOf(user, call))
        rejected(noTools, listOf(user, LlmMessage("tool", "{}", toolCallId = "id")))
        assertEquals(0, server.requestCount)
    }

    @Test fun dialectStreamingAndOutputLimitsShapeThePayloadWithoutGuessingUnknownLimits() = runBlocking {
        suspend fun request(profile: ProviderCapabilities): JSONObject {
            server.enqueue(MockResponse().setBody(cannedBody(contentJsonLiteral("ok"))))
            val client = OpenAiCompatibleClient(endpoint(), API_KEY, MODEL, capabilities = profile)
            assertEquals("ok", client.complete(SYSTEM, USER, 3000))
            val recorded = server.takeRequest()
            if (profile.streaming == false) assertEquals("application/json", recorded.getHeader("Accept"))
            return JSONObject(recorded.body.readUtf8())
        }
        val standard = request(ProviderCapabilities())
        assertTrue(standard.getBoolean("stream"))
        assertTrue(standard.has("stream_options"))
        assertFalse(standard.has("max_tokens"))
        assertFalse(standard.has("max_completion_tokens"))

        val nonStreaming = request(ProviderCapabilities(streaming = false, toolCalling = false, outputTokens = 512))
        assertFalse(nonStreaming.getBoolean("stream"))
        assertFalse(nonStreaming.has("stream_options"))
        assertEquals(512, nonStreaming.getInt("max_tokens"))

        val legacy = request(ProviderCapabilities(dialect = ChatDialect.LEGACY, contextTokens = 4096))
        assertTrue(legacy.getBoolean("stream"))
        assertFalse(legacy.has("stream_options"))
        assertEquals(1024, legacy.getInt("max_tokens"))

        val reasoning = request(ProviderCapabilities(
            dialect = ChatDialect.REASONING, contextTokens = 8192, outputTokens = Int.MAX_VALUE,
        ))
        assertFalse(reasoning.has("temperature"))
        assertFalse(reasoning.has("max_tokens"))
        assertEquals(4096, reasoning.getInt("max_completion_tokens"))
    }

    @Test fun contextBudgetReservesOutputAndKeepsOnlyCompleteToolExchanges() = runBlocking {
        val profile = ProviderCapabilities(toolCalling = true, contextTokens = 2048, outputTokens = 512)
        val client = OpenAiCompatibleClient(endpoint(), API_KEY, MODEL, capabilities = profile)
        val tools = listOf(com.example.qqaihelper.agent.ToolDescription("query", "{}", "查询"))
        fun turn(text: String, id: String) = listOf(
            LlmMessage("user", text),
            LlmMessage("assistant", "", listOf(ToolCall(id, "query", "{}"))),
            LlmMessage("tool", "result", toolCallId = id),
        )
        // The older assistant and tool result fit individually. The user message does not.
        val history = turn("旧".repeat(500), "old") + turn(USER, "current")
        server.enqueue(MockResponse().setBody(cannedBody(contentJsonLiteral("ok"))))
        client.completeAgent(SYSTEM, history, tools, 3000)
        val request = JSONObject(server.takeRequest().body.readUtf8())
        assertEquals(512, request.getInt("max_tokens"))
        val rows = request.getJSONArray("messages")
        assertEquals(4, rows.length())
        assertEquals(USER, rows.getJSONObject(1).getString("content"))
        assertEquals("current", rows.getJSONObject(2).getJSONArray("tool_calls").getJSONObject(0).getString("id"))
        assertEquals("current", rows.getJSONObject(3).getString("tool_call_id"))
    }

    @Test fun contextCountsSystemToolsResultsAndMediaEvenWithinTheByteBudget() = runBlocking {
        val profile = ProviderCapabilities(imageInput = true, fileInput = true, contextTokens = 1024, outputTokens = 256)
        val client = OpenAiCompatibleClient(endpoint(), API_KEY, MODEL, capabilities = profile)
        val big = "字".repeat(230)
        val user = LlmMessage("user", USER)
        suspend fun rejected(system: String, history: List<LlmMessage>, description: String = "查询") {
            val tools = listOf(com.example.qqaihelper.agent.ToolDescription("query", "{}", description))
            val error = runCatching { client.completeAgent(system, history, tools, 3000) }.exceptionOrNull() as LlmException
            assertEquals(LlmException.Kind.LIMIT, error.kind)
            assertTrue(error.message.orEmpty().contains("上下文"))
        }
        rejected(big, listOf(user))
        rejected(SYSTEM, listOf(user), description = big)
        rejected(SYSTEM, listOf(user, LlmMessage("assistant", "", listOf(ToolCall("id", "query", "{}"))),
            LlmMessage("tool", big, toolCallId = "id")))
        for (mime in listOf("image/png", "application/pdf")) {
            rejected(SYSTEM, listOf(user.copy(attachments = listOf(LlmAttachment("sample", mime, byteArrayOf(1))))))
        }
        assertEquals(0, server.requestCount)
    }

    @Test fun textImagesAndFileAreSentInOrderToTheSameSelectedModel() = runBlocking {
        server.enqueue(MockResponse().setBody(cannedBody(contentJsonLiteral("received"))))
        val message = LlmMessage(
            role = "user",
            content = "请一起查看这些附件",
            attachments = listOf(
                LlmAttachment("first.png", "image/png", byteArrayOf(1, 2, 3)),
                LlmAttachment("second.jpg", "image/jpeg", byteArrayOf(4, 5, 6)),
                LlmAttachment("schedule.pdf", "application/pdf", byteArrayOf(7, 8, 9)),
            ),
        )
        assertEquals("received", OpenAiCompatibleClient(
            endpoint(), API_KEY, MODEL, capabilities = ProviderCapabilities(imageInput = true, fileInput = true),
        ).completeConversation(SYSTEM, listOf(message), 3000))
        val request = JSONObject(server.takeRequest().body.readUtf8())
        assertEquals(MODEL, request.getString("model"))
        val sent = request.getJSONArray("messages").getJSONObject(1)
        val parts = sent.getJSONArray("content")
        assertEquals("text", parts.getJSONObject(0).getString("type"))
        assertEquals("请一起查看这些附件", parts.getJSONObject(0).getString("text"))
        assertEquals("image_url", parts.getJSONObject(1).getString("type"))
        assertTrue(parts.getJSONObject(1).getJSONObject("image_url").getString("url").startsWith("data:image/png;base64,"))
        assertEquals("image_url", parts.getJSONObject(2).getString("type"))
        assertEquals("file", parts.getJSONObject(3).getString("type"))
        assertEquals("schedule.pdf", parts.getJSONObject(3).getJSONObject("file").getString("filename"))
        assertTrue(parts.getJSONObject(3).getJSONObject("file").getString("file_data").startsWith("data:application/pdf;base64,"))
        assertFalse(request.toString().contains("/data/user/"))
        assertFalse(request.toString().contains(API_KEY))
    }

    @Test fun imageAndFileAreDeniedUnlessEndpointCapabilitiesWereExplicitlyConfigured() = runBlocking {
        val messages = listOf(LlmMessage("user", "review", attachments = listOf(
            LlmAttachment("photo.png", "image/png", byteArrayOf(1)),
        )))
        val error = runCatching {
            OpenAiCompatibleClient(endpoint(), API_KEY, MODEL).completeConversation(SYSTEM, messages, 3000)
        }.exceptionOrNull() as LlmException
        assertEquals(LlmException.Kind.ATTACHMENT, error.kind)
        assertTrue(error.message.orEmpty().contains("明确配置"))
        assertEquals(0, server.requestCount)
    }

    @Test fun localOrOversizedAttachmentsAreRejectedBeforeNetworking() = runBlocking {
        val msg = LlmMessage("user", "prompt", attachments = listOf(LlmAttachment("photo.png", "image/png", ByteArray(512))))
        val local = OpenAiCompatibleClient(endpoint(), API_KEY, MODEL, localModel = true)
        val limited = OpenAiCompatibleClient(
            endpoint(), API_KEY, MODEL, limits = ChatTransportLimits(requestBytes = 256),
            capabilities = ProviderCapabilities(imageInput = true),
        )
        assertEquals(LlmException.Kind.ATTACHMENT, (runCatching {
            local.completeConversation(SYSTEM, listOf(msg), 3000)
        }.exceptionOrNull() as LlmException).kind)
        assertEquals(LlmException.Kind.LIMIT, (runCatching {
            limited.completeConversation(SYSTEM, listOf(msg), 3000)
        }.exceptionOrNull() as LlmException).kind)
        assertEquals(0, server.requestCount)
    }

    @Test fun enforceUtf8RequestLimitBeforeSendingAndBoundChunkedResponses() {
        val client = OpenAiCompatibleClient(endpoint(), API_KEY, MODEL,
            limits = ChatTransportLimits(requestBytes = 512, responseBytes = 256, streamBytes = 2048))
        fun expectLimit(user: String) {
            val error = assertThrows(LlmException::class.java) { runBlocking { client.complete(SYSTEM, user, 3000) } }
            assertEquals(LlmException.Kind.LIMIT, error.kind)
            assertFalse(error.message.orEmpty().contains(API_KEY))
        }
        expectLimit("字".repeat(200))
        assertEquals(0, server.requestCount)
        server.enqueue(MockResponse().setChunkedBody("a".repeat(257), 50))
        expectLimit(USER)
        val text = "字".repeat(48)
        val frame = """data: {"choices":[{"delta":{"content":"$text"}}]}""" + "\n\n"
        server.enqueue(MockResponse().setHeader("Content-Type", "text/event-stream")
            .setChunkedBody(frame.repeat(2) + "data: [DONE]\n\n", 64))
        expectLimit(USER)
        server.enqueue(MockResponse().setHeader("Content-Type", "text/event-stream")
            .setChunkedBody(":" + "x".repeat(2048), 64))
        expectLimit(USER)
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
        assertTrue("streaming must be requested to detect the first generated content", body.getBoolean("stream"))
    }

    @Test
    fun returnsOnlyContentFromFullOpenAiResponseEnvelope() {
        server.enqueue(MockResponse().setBody(cannedBody(contentJsonLiteral("决策文本"))))

        val content = runBlocking {
            OpenAiCompatibleClient(endpoint(), API_KEY, MODEL).complete(SYSTEM, USER, 5000)
        }

        assertEquals("决策文本", content)
    }

    @Test fun reportsNonStreamingProviderTokenUsageWithoutStoringRequestContent() = runBlocking {
        server.enqueue(MockResponse().setBody(cannedBody(contentJsonLiteral("ok"))))
        val reports = mutableListOf<ModelUsageReport>()
        val client = OpenAiCompatibleClient(endpoint(), API_KEY, MODEL,
            callPurpose = "manual_analysis", onUsage = reports::add)

        assertEquals("ok", client.complete(SYSTEM, USER, 5000))
        assertEquals(ModelUsageReport(MODEL, "manual_analysis", "cloud", true,
            ProviderTokenUsage(10, 5, 15)), reports.single())
        val request = JSONObject(server.takeRequest().body.readUtf8())
        assertTrue(request.getJSONObject("stream_options").getBoolean("include_usage"))
        assertFalse(reports.single().toString().contains(API_KEY))
        assertFalse(reports.single().toString().contains(USER))
    }

    @Test fun reportsUsageFromTheFinalStreamingChunkAndCountsProviderFailure() = runBlocking {
        server.enqueue(MockResponse().setHeader("Content-Type", "text/event-stream").setBody(
            """data: {"choices":[{"delta":{"content":"ready"}}]}""" + "\n\n" +
                """data: {"choices":[],"usage":{"prompt_tokens":12,"completion_tokens":4,"total_tokens":16}}""" + "\n\n" +
                "data: [DONE]\n\n"
        ))
        val reports = mutableListOf<ModelUsageReport>()
        val client = OpenAiCompatibleClient(endpoint(), API_KEY, MODEL,
            callPurpose = "agent_chat", onUsage = reports::add)
        assertEquals("ready", client.complete(SYSTEM, USER, 5000))
        assertEquals(ProviderTokenUsage(12, 4, 16), reports.single().tokens)

        server.enqueue(MockResponse().setResponseCode(503).setBody("private provider response"))
        assertTrue(runCatching { client.complete(SYSTEM, USER, 5000) }.isFailure)
        assertEquals(2, reports.size)
        assertFalse(reports.last().success)
        assertEquals(null, reports.last().tokens)
    }

    @Test fun localPlaceholderIsUnknownAndCloudZeroIsAnExplicitCount() = runBlocking {
        val reports = mutableListOf<ModelUsageReport>()
        for (local in listOf(true, false)) {
            server.enqueue(MockResponse().setBody(
                """{"choices":[{"message":{"content":"ok"}}],"usage":{"prompt_tokens":0,"completion_tokens":0,"total_tokens":0}}"""
            ))
            OpenAiCompatibleClient(endpoint(), API_KEY, MODEL, localModel = local, onUsage = reports::add)
                .complete(SYSTEM, USER, 5000)
        }
        assertEquals(listOf(
            ModelUsageReport(MODEL, "general", "local", true),
            ModelUsageReport(MODEL, "general", "cloud", true, ProviderTokenUsage(0, 0, 0)),
        ), reports)
    }

    @Test fun interruptedStreamRecordsOnceWithOnlyExplicitCountersAndNoInferredTotal() = runBlocking {
        val reports = mutableListOf<ModelUsageReport>()
        server.enqueue(MockResponse().setHeader("Content-Type", "text/event-stream").setBody(
            """data: {"choices":[{"delta":{"content":"partial"}}],"usage":{"prompt_tokens":5}}""" + "\n\n" +
                """data: {"choices":[],"usage":{"prompt_tokens":5,"completion_tokens":4,"total_tokens":"9"}}""" + "\n\n"
        ))
        val client = OpenAiCompatibleClient(endpoint(), API_KEY, MODEL, onUsage = reports::add)
        assertTrue(runCatching { client.complete(SYSTEM, USER, 5000) }.exceptionOrNull() is LlmException)
        assertEquals(ModelUsageReport(MODEL, "general", "cloud", false, ProviderTokenUsage(5, 4)), reports.single())

        server.enqueue(MockResponse().setBody(
            """{"choices":[{"message":{"content":"ok"}}],"usage":{"prompt_tokens":-1,"completion_tokens":1.5,"total_tokens":9223372036854775807}}"""
        ))
        assertEquals("ok", client.complete(SYSTEM, USER, 5000))
        assertEquals(ModelUsageReport(MODEL, "general", "cloud", true), reports.last())
    }

    @Test fun rejectedAttachmentDoesNotCountAsAnInferenceAndStatisticsCannotFailAResponse() = runBlocking {
        var reports = 0
        val client = OpenAiCompatibleClient(endpoint(), API_KEY, MODEL, onUsage = {
            reports++
            throw IOException("statistics unavailable")
        })
        val input = LlmMessage("user", USER, attachments = listOf(LlmAttachment("scan.png", "image/png", byteArrayOf(1))))
        assertTrue(runCatching { client.completeConversation(SYSTEM, listOf(input), 5000) }.isFailure)
        assertEquals(0, reports)
        assertEquals(0, server.requestCount)
        server.enqueue(MockResponse().setBody(cannedBody(contentJsonLiteral("ok"))))
        assertEquals("ok", client.complete(SYSTEM, USER, 5000))
        assertEquals(1, reports)
    }

    @Test
    fun deferredRequestsRespectEndpointChangesAndKeyRemoval() = runBlocking {
        val app = RuntimeEnvironment.getApplication()
        val prefs = app.getSharedPreferences(AiOptionsActivity.PREFS_NAME, Context.MODE_PRIVATE)
        val client = DeferredLlmClient { OpenAiCompatibleClient.from(app) }
        val history = listOf(LlmMessage("user", USER))
        MockWebServer().use { next ->
            next.start()
            fun select(url: String, key: String?, name: String) {
                prefs.edit().clear()
                    .putString(AiOptionsActivity.KEY_API_URL, url)
                    .putString(AiOptionsActivity.KEY_API_KEY, key)
                    .putString(AiOptionsActivity.KEY_MODEL_NAME, name).commit()
            }
            select(endpoint(), API_KEY, MODEL)
            server.enqueue(MockResponse().setBody(cannedBody(contentJsonLiteral("first"))))
            assertEquals("first", client.complete(SYSTEM, USER, 3000))
            val url = next.url("/v1").toString()
            select(url, "replacement-key", "next-model")
            next.enqueue(MockResponse().setBody(cannedBody(contentJsonLiteral("second"))))
            assertEquals("second", client.completeConversation(SYSTEM, history, 3000))
            val request = next.takeRequest()
            assertEquals("Bearer replacement-key", request.getHeader("Authorization"))
            assertEquals("next-model", JSONObject(request.body.readUtf8()).getString("model"))
            select(url, null, "next-model")
            val error = runCatching { client.completeAgent(SYSTEM, history, emptyList(), 3000) }.exceptionOrNull()
            assertEquals(LlmException.Kind.CONFIGURATION, (error as LlmException).kind)
            assertEquals(1, server.requestCount)
            assertEquals(1, next.requestCount)
        }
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
    fun thinkingTokenDisablesFirstOutputDeadlineDuringIdleGapBeforeAnswer() = runBlocking {
        val listener = ServerSocket(0, 1, InetAddress.getLoopbackAddress())
        val thinkingEvent = "data: {\"choices\":[{\"delta\":{\"reasoning_content\":\"Let me think\"}}]}\n\n"
        val answerEvents = "data: {\"choices\":[{\"delta\":{\"content\":\"Answer\"}}]}\n\ndata: [DONE]\n\n"
        val fullBody = (thinkingEvent + answerEvents).toByteArray(Charsets.UTF_8)
        val serverFailure = arrayOfNulls<Throwable>(1)
        val serverThread = Thread {
            try {
                listener.accept().use { socket ->
                    socket.soTimeout = 5_000
                    val input = socket.getInputStream()
                    fun readHttpLine(): String {
                        val bytes = java.io.ByteArrayOutputStream()
                        while (true) {
                            val byte = input.read()
                            if (byte < 0 || byte == '\n'.code) break
                            if (byte != '\r'.code) bytes.write(byte)
                        }
                        return bytes.toString(Charsets.US_ASCII.name())
                    }
                    var requestBodyLength = 0
                    while (true) {
                        val line = readHttpLine()
                        if (line.isEmpty()) break
                        if (line.startsWith("Content-Length:", ignoreCase = true)) {
                            requestBodyLength = line.substringAfter(':').trim().toInt()
                        }
                    }
                    var remaining = requestBodyLength
                    val requestBuffer = ByteArray(4096)
                    while (remaining > 0) {
                        val read = input.read(requestBuffer, 0, minOf(remaining, requestBuffer.size))
                        if (read < 0) error("Client closed before its request body was complete")
                        remaining -= read
                    }

                    val output = socket.getOutputStream()
                    output.write(
                        ("HTTP/1.1 200 OK\r\n" +
                            "Content-Type: text/event-stream\r\n" +
                            "Content-Length: ${fullBody.size}\r\n" +
                            "Connection: close\r\n\r\n").toByteArray(Charsets.US_ASCII)
                    )
                    output.flush()
                    output.write(thinkingEvent.toByteArray(Charsets.UTF_8))
                    output.flush()
                    // Simulate a model that emits its first reasoning token, then thinks silently
                    // for much longer than the first-output timeout before returning answer tokens.
                    Thread.sleep(1_500)
                    output.write(answerEvents.toByteArray(Charsets.UTF_8))
                    output.flush()
                }
            } catch (failure: Throwable) {
                serverFailure[0] = failure
            }
        }.apply { start() }

        val sawThinking = AtomicBoolean(false)
        val startedAt = System.nanoTime()
        try {
            val content = OpenAiCompatibleClient(
                "http://127.0.0.1:${listener.localPort}/v1/chat/completions", API_KEY, MODEL
            ).completeConversation(
                SYSTEM,
                listOf(LlmMessage("user", USER)),
                timeoutMs = 300,
                onThinking = { sawThinking.set(true) },
            )
            val elapsedMs = (System.nanoTime() - startedAt) / 1_000_000
            assertEquals("Answer", content)
            assertTrue("the first reasoning token should be surfaced", sawThinking.get())
            assertTrue("an idle gap after the first token must not time out; elapsed=${elapsedMs}ms", elapsedMs > 300)
        } finally {
            listener.close()
            serverThread.join(2_000)
        }
        assertEquals(null, serverFailure[0])
    }

    @Test
    fun firstResponseByteDisablesTheBudgetForLegacyNonStreamingResponses() {
        val listener = ServerSocket(0, 1, InetAddress.getLoopbackAddress())
        val responseBody = """{"choices":[{"message":{"content":"A delayed full answer"}}]}"""
        val serverThread = Thread {
            listener.accept().use { socket ->
                val input = socket.getInputStream()
                fun readHttpLine(): String {
                    val bytes = java.io.ByteArrayOutputStream()
                    while (true) {
                        val byte = input.read()
                        if (byte < 0 || byte == '\n'.code) break
                        if (byte != '\r'.code) bytes.write(byte)
                    }
                    return bytes.toString(Charsets.US_ASCII.name())
                }
                var contentLength = 0
                while (true) {
                    val line = readHttpLine()
                    if (line.isEmpty()) break
                    if (line.startsWith("Content-Length:", ignoreCase = true)) {
                        contentLength = line.substringAfter(':').trim().toInt()
                    }
                }
                repeat(contentLength) { if (input.read() < 0) error("incomplete test request") }
                val output = socket.getOutputStream()
                output.write(
                    ("HTTP/1.1 200 OK\r\n" +
                        "Content-Type: application/json\r\n" +
                        "Content-Length: ${responseBody.toByteArray().size}\r\n" +
                        "Connection: close\r\n\r\n").toByteArray(Charsets.US_ASCII)
                )
                output.flush()
                output.write(responseBody.substring(0, 1).toByteArray())
                output.flush()
                Thread.sleep(1_500)
                output.write(responseBody.substring(1).toByteArray())
                output.flush()
            }
        }.apply { start() }

        val startedAt = System.nanoTime()
        try {
            val result = runBlocking {
                OpenAiCompatibleClient("http://127.0.0.1:${listener.localPort}/v1/chat/completions", API_KEY, MODEL)
                    .complete(SYSTEM, USER, timeoutMs = 300)
            }
            val elapsedMs = (System.nanoTime() - startedAt) / 1_000_000
            assertEquals("A delayed full answer", result)
            assertTrue("body completion should exceed the first-byte budget", elapsedMs > 300)
        } finally {
            listener.close()
            serverThread.join(2_000)
        }
    }

    @Test
    fun timeoutAppliesOnlyUntilTheFirstGeneratedStreamToken() {
        server.enqueue(
            MockResponse()
                .setHeader("Content-Type", "text/event-stream")
                .setBody("data: {\"choices\":[{\"delta\":{\"content\":\"late\"}}]}\n\n")
                .setBodyDelay(1500, TimeUnit.MILLISECONDS)
        )

        val startedAt = System.nanoTime()
        try {
            runClient(timeoutMs = 300)
            fail("超时应当抛 LlmException，但调用成功了")
        } catch (expected: LlmException) {
            assertEquals(LlmException.TimeoutStage.FIRST_OUTPUT, expected.timeoutStage)
            assertTrue("超时消息应可读，实际: ${expected.message}", expected.message != null)
        }
        val elapsedMs = (System.nanoTime() - startedAt) / 1_000_000
        assertTrue(
            "首个流式 token 等待超时应在服务端 1500ms 延迟前失败，实际耗时 ${elapsedMs}ms",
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

        val reports = mutableListOf<ModelUsageReport>()
        runBlocking {
            val request = launch {
                OpenAiCompatibleClient(endpoint(), API_KEY, MODEL, client, onUsage = reports::add)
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
            assertEquals(ModelUsageReport(MODEL, "general", "cloud", false), reports.single())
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
