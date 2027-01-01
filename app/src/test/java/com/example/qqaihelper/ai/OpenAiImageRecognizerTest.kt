package com.example.qqaihelper.ai

import java.io.ByteArrayInputStream
import java.math.BigInteger
import java.net.InetAddress
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.Signature
import java.security.cert.CertificateFactory
import java.util.Base64
import java.util.Date
import java.util.concurrent.TimeUnit
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.Call
import okhttp3.EventListener
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okio.buffer
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.bouncycastle.asn1.DERBitString
import org.bouncycastle.asn1.DERSequence
import org.bouncycastle.asn1.x500.X500Name
import org.bouncycastle.asn1.x509.AlgorithmIdentifier
import org.bouncycastle.asn1.x509.Extension
import org.bouncycastle.asn1.x509.ExtensionsGenerator
import org.bouncycastle.asn1.x509.GeneralName
import org.bouncycastle.asn1.x509.GeneralNames
import org.bouncycastle.asn1.x509.SubjectPublicKeyInfo
import org.bouncycastle.asn1.x509.Time
import org.bouncycastle.asn1.x509.V3TBSCertificateGenerator
import org.bouncycastle.asn1.x9.X9ObjectIdentifiers
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class OpenAiImageRecognizerTest {
    private lateinit var tls: TestTls
    private lateinit var server: MockWebServer

    @Before
    fun setUp() {
        tls = TestTls()
        server = tls.startServer()
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test fun explicitKeylessLoopbackUsesTheSelectedPortAndNoAuthorizationHeader() = runBlocking {
        MockWebServer().use { phone ->
            phone.enqueue(MockResponse().setBody(success()))
            val local = ImageEndpoint(phone.url("/v1").toString(), "", MODEL)
            assertEquals("Study group at 15:00", OpenAiImageRecognizer(local).recognize(png()))
            val sent = checkNotNull(phone.takeRequest(2, TimeUnit.SECONDS))
            assertEquals("/v1/chat/completions", sent.path)
            assertNull(sent.getHeader("Authorization"))
        }
    }

    @Test
    fun sendsOnlyExtractionInstructionAndImageToTheAdvertisedHttpsDestination() = runBlocking {
        server.enqueue(MockResponse().setBody(success()))
        val endpoint = endpoint()

        assertEquals("Study group at 15:00", OpenAiImageRecognizer(endpoint, tls.client).recognize(png()))

        val recorded = checkNotNull(server.takeRequest(2, TimeUnit.SECONDS))
        assertNotNull(recorded.handshake)
        assertEquals("https://${recorded.requestUrl!!.host}:${recorded.requestUrl!!.port}", endpoint.displayDestination)
        assertEquals("POST", recorded.method)
        assertEquals(PATH, recorded.path)
        assertEquals("Bearer $API_KEY", recorded.getHeader("Authorization"))
        assertTrue(recorded.getHeader("Content-Type")!!.startsWith("application/json"))
        val body = JSONObject(recorded.body.readUtf8())
        assertEquals(setOf("model", "messages", "stream", "stream_options"), body.keys().asSequence().toSet())
        assertEquals(MODEL, body.getString("model"))
        val messages = body.getJSONArray("messages")
        assertEquals(1, messages.length())
        val message = messages.getJSONObject(0)
        assertEquals(setOf("role", "content"), message.keys().asSequence().toSet())
        assertEquals("user", message.getString("role"))
        val parts = message.getJSONArray("content")
        assertEquals(2, parts.length())
        val instruction = parts.getJSONObject(0)
        assertEquals(setOf("type", "text"), instruction.keys().asSequence().toSet())
        assertEquals("text", instruction.getString("type"))
        assertTrue(body.getBoolean("stream"))
        assertTrue(body.getJSONObject("stream_options").getBoolean("include_usage"))
        assertTrue(instruction.getString("text").contains("每行"))
        assertTrue(instruction.getString("text").contains("起止时间"))
        val image = parts.getJSONObject(1)
        assertEquals(setOf("type", "image_url"), image.keys().asSequence().toSet())
        assertEquals("image_url", image.getString("type"))
        val imageUrl = image.getJSONObject("image_url")
        assertEquals(setOf("url"), imageUrl.keys().asSequence().toSet())
        assertEquals("data:image/png;base64,$PNG", imageUrl.getString("url"))
        assertEquals(1, server.requestCount)
    }

    @Test fun resolvesVersionBaseAndPreservesCustomImageRoutesAndQueries() = runBlocking {
        for ((saved, expected) in listOf(
            "/v1" to PATH, "/gateway/v1/?tenant=test" to "/gateway$PATH?tenant=test",
            "$PATH/" to PATH, "/custom/vision?mode=read" to "/custom/vision?mode=read",
        )) {
            server.enqueue(MockResponse().setBody(success()))
            val target = ImageEndpoint(server.url(saved).toString(), API_KEY, MODEL)
            OpenAiImageRecognizer(target, tls.client).recognize(png())
            assertEquals(expected, server.takeRequest().path)
        }
    }

    @Test fun imageRecognitionReportsOnlyProviderTokenUsage() = runBlocking {
        server.enqueue(MockResponse().setBody(
            """{"choices":[{"message":{"content":"recognized"}}],"usage":{"prompt_tokens":23,"completion_tokens":8,"total_tokens":31}}"""
        ))
        val reports = mutableListOf<ModelUsageReport>()
        val client = OpenAiImageRecognizer(endpoint(), tls.client, onUsage = reports::add)
        assertEquals("recognized", client.recognize(png()))
        assertEquals(ModelUsageReport(MODEL, "image_recognition", "cloud", true,
            ProviderTokenUsage(23, 8, 31)), reports.single())

        server.enqueue(MockResponse().setBody(success()))
        val missing = mutableListOf<ModelUsageReport>()
        assertEquals("Study group at 15:00", OpenAiImageRecognizer(endpoint(), tls.client, onUsage = missing::add).recognize(png()))
        assertEquals(null, missing.single().tokens)
    }

    @Test fun acceptsNullUsageAndReadsImageTokenTrailerAfterStop() = runBlocking {
        val reports = mutableListOf<ModelUsageReport>()
        val client = OpenAiImageRecognizer(endpoint(), tls.client, onUsage = reports::add)
        server.enqueue(MockResponse().setHeader("Content-Type", "text/event-stream").setBody(
            """data: {"choices":[{"delta":{"content":"photo"}}],"usage":null}""" + "\n\n" +
                """data: {"choices":[{"delta":{},"finish_reason":"stop"}],"usage":null}""" + "\n\n" +
                """data: {"choices":[],"usage":{"prompt_tokens":14,"completion_tokens":7,"total_tokens":21}}""" +
                "\n\ndata: [DONE]\n\n"
        ))
        assertEquals("photo", client.recognize(png()))
        assertEquals(ModelUsageReport(MODEL, "image_recognition", "cloud", true,
            ProviderTokenUsage(14, 7, 21)), reports.single())

        server.enqueue(MockResponse().setResponseCode(503).setBody("sensitive diagnostic"))
        assertTrue(runCatching { client.recognize(png()) }.exceptionOrNull() is ImageRecognitionException)
        assertEquals(2, reports.size)
        assertEquals(ModelUsageReport(MODEL, "image_recognition", "cloud", false), reports.last())
    }

    @Test fun acceptsOnlyVisibleTextPartsAndNeverReasoningOrTruncatedRows() = runBlocking {
        server.enqueue(MockResponse().setBody(success("""[{"type":"reasoning","text":"private"},{"type":"text","text":"A"},{"type":"text","text":"B"}]""")))
        assertEquals("AB", OpenAiImageRecognizer(endpoint(), tls.client).recognize(png()))
        server.enqueue(MockResponse().setBody("""{"choices":[{"message":{"content":"partial"},"finish_reason":"length"}]}"""))
        assertEquals(ImageRecognitionException.Reason.INVALID_RESPONSE, failure().reason)
    }

    @Test fun progressingStreamRenewsDeadlineAndOnlyCompleteVisibleRowsReachReview() = runBlocking {
        // MockWebServer throttles request bytes too; leave room for the entire upload.
        val first = ":" + " ".repeat(4096) + "\n\n" + "data: {\"choices\":[{\"delta\":{\"reasoning_content\":\"private\"}}]}\n\n"
        val answer = "data: {\"choices\":[{\"delta\":{\"content\":\"two rows\"}}]}\n\n"
        val answerChunk = answer + ":".padEnd(first.length - answer.length - 2) + "\n\n"
        // Model frames arrive 1.2 seconds apart, but completion arrives after both deadlines.
        server.enqueue(MockResponse().setHeader("Content-Type", "text/event-stream")
            .setBody(first + answerChunk + "data: [DONE]\n\n")
            .throttleBody(first.length.toLong(), 1200, TimeUnit.MILLISECONDS))
        val client = tls.client.newBuilder().readTimeout(300, TimeUnit.MILLISECONDS).build()
        val recognizer = OpenAiImageRecognizer(endpoint(), client,
            firstOutputTimeoutMillis = 900, idleTimeoutMillis = 1_900)
        assertEquals("two rows", recognizer.recognize(png()))
        server.enqueue(MockResponse().setHeader("Content-Type", "text/event-stream").setBody(answer))
        assertEquals(ImageRecognitionException.Reason.INVALID_RESPONSE, failure().reason)
    }

    @Test fun timesOutWhenOnlyHeartbeatsFollowPartialOutput() {
        val partial = "partial schedule"
        val first = ":" + " ".repeat(4096) + "\n\n" +
            """data: {"choices":[{"delta":{"content":"$partial"}}]}""" + "\n\n"
        val heartbeat = ": heartbeat".padEnd(first.length - 2) + "\n\n"
        server.enqueue(MockResponse().setHeader("Content-Type", "text/event-stream")
            .setBody(first + heartbeat.repeat(8) + "data: [DONE]\n\n")
            .throttleBody(first.length.toLong(), 250, TimeUnit.MILLISECONDS))
        val client = tls.client.newBuilder().protocols(listOf(Protocol.HTTP_1_1)).build()
        val recognizer = OpenAiImageRecognizer(endpoint(), client,
            firstOutputTimeoutMillis = 5_000, idleTimeoutMillis = 1_000)

        val error = failure(recognizer)
        assertEquals(ImageRecognitionException.Reason.TIMEOUT, error.reason)
        assertSanitized(error, API_KEY, partial)
        assertEquals(1, server.requestCount)
    }

    @Test fun partialJsonTimesOutAndNextRequestCanSucceed() = runBlocking {
        val client = tls.client.newBuilder().protocols(listOf(Protocol.HTTP_1_1)).build()
        // MockWebServer.start() binds only the first localhost address. After cancellation
        // OkHttp can prefer the other, unbound address on a dual-stack host.
        val address = requireNotNull(InetAddress.getByName("localhost").hostAddress)
        val url = server.url(PATH).newBuilder().host(address).build()
        val recognizer = OpenAiImageRecognizer(ImageEndpoint(url.toString(), API_KEY, MODEL), client,
            firstOutputTimeoutMillis = 5_000, idleTimeoutMillis = 500)
        server.enqueue(MockResponse().setBody(" ".repeat(4096) + success())
            .throttleBody(4096, 1500, TimeUnit.MILLISECONDS))
        assertEquals(ImageRecognitionException.Reason.TIMEOUT, failure(recognizer).reason)
        server.enqueue(MockResponse().setBody(success()))
        assertEquals("Study group at 15:00", recognizer.recognize(png()))
        assertEquals(2, server.requestCount)
    }

    @Test fun validStopWithoutDoneIsAcceptedButErrorAfterPartialOutputIsNot() = runBlocking {
        val content = """data: {"choices":[{"delta":{"content":"schedule"}}]}""" + "\n\n"
        val stop = """data: {"choices":[{"delta":{},"finish_reason":"stop"}]}""" + "\n\n"
        val error = """data: {"error":{"message":"private diagnostic"}}""" + "\n\ndata: [DONE]\n\n"
        server.enqueue(MockResponse().setHeader("Content-Type", "text/event-stream").setBody(content + stop))
        assertEquals("schedule", OpenAiImageRecognizer(endpoint(), tls.client).recognize(png()))
        server.enqueue(MockResponse().setHeader("Content-Type", "text/event-stream").setBody(content + error))
        assertEquals(ImageRecognitionException.Reason.INVALID_RESPONSE, failure().reason)
    }

    @Test fun streamedEnvelopeOverheadDoesNotTruncateAValidTable() = runBlocking {
        val row = "课程 2030-01-03 14:00-16:00 A301"
        val event = "data: {\"id\":\"${"x".repeat(420)}\",\"choices\":[{\"delta\":{\"content\":\"$row\\n\"}}]}\n\n"
        server.enqueue(MockResponse().setHeader("Content-Type", "text/event-stream")
            .setBody(event.repeat(550) + "data: [DONE]\n\n"))
        assertEquals("$row\n".repeat(550), OpenAiImageRecognizer(endpoint(), tls.client).recognize(png()))
    }

    @Test fun oversizedStreamEventIsRejectedBeforeParsing() {
        // Chunk framing belongs to HTTP/1.1; MockWebServer otherwise sends the chunk
        // sizes as literal event data over HTTP/2.
        val client = tls.client.newBuilder().protocols(listOf(Protocol.HTTP_1_1)).build()
        server.enqueue(MockResponse().setHeader("Content-Type", "text/event-stream")
            .setChunkedBody("data: " + "x".repeat(256 * 1024) + "\n\n", 4096))
        assertEquals(ImageRecognitionException.Reason.RESPONSE_TOO_LARGE, failure(OpenAiImageRecognizer(endpoint(), client)).reason)
    }

    @Test
    fun reportsCanonicalHostAndEffectivePortWithoutCredentials() {
        val endpoint = ImageEndpoint("https://EXAMPLE.test$PATH?hidden=value", API_KEY, MODEL)
        assertEquals("https://example.test:443", endpoint.displayDestination)
        assertFalse(endpoint.toString().contains(API_KEY))
        assertEquals("https://[::1]:9443", ImageEndpoint("https://[::1]:9443$PATH", API_KEY, MODEL).displayDestination)
    }

    @Test
    fun rejectsInvalidConfigurationWithoutEchoingTheUrlOrCredentials() {
        val invalidUrls = listOf(
            "http://example.test$PATH",
            "https://$API_KEY@example.test$PATH",
            "https://@example.test$PATH",
            "https://example.test$PATH#$API_KEY",
            "invalid:$API_KEY",
        )
        invalidUrls.forEach { url ->
            val error = assertThrows(ImageRecognitionException::class.java) { ImageEndpoint(url, API_KEY, MODEL) }
            assertEquals(ImageRecognitionException.Reason.INVALID_CONFIGURATION, error.reason)
            assertSanitized(error, API_KEY, url)
        }
        val headerError = assertThrows(ImageRecognitionException::class.java) {
            ImageEndpoint(endpointUrl(), "$API_KEY\r\nInjected: value", MODEL)
        }
        assertSanitized(headerError, API_KEY, "Injected")
    }

    @Test
    fun doesNotFollowRedirectToAnotherHttpsEndpoint() {
        tls.startServer().use { other ->
            other.enqueue(MockResponse().setBody(success()))
            server.enqueue(MockResponse().setResponseCode(307).addHeader("Location", other.url(PATH)))
            val error = failure()
            assertEquals(ImageRecognitionException.Reason.HTTP_ERROR, error.reason)
            assertEquals(307, error.statusCode)
            assertEquals(1, server.requestCount)
            assertEquals(0, other.requestCount)
        }
    }

    @Test
    fun doesNotReplayAnUploadWhenTheProviderRequestsAnImmediateRetry() {
        server.enqueue(MockResponse().setResponseCode(503).addHeader("Retry-After", "0"))
        server.enqueue(MockResponse().setBody(success()))
        assertEquals(503, failure().statusCode)
        assertEquals(1, server.requestCount)
    }

    @Test
    fun cancellationDiagnosticUsesDelayedBodyAndFailureHook() = runBlocking {
        val headersArrived = CompletableDeferred<Unit>()
        val cancellationObserved = CompletableDeferred<Boolean>()
        val client = tls.client.newBuilder().protocols(listOf(Protocol.HTTP_1_1)).eventListener(object : EventListener() {
            override fun responseHeadersEnd(call: Call, response: okhttp3.Response) {
                headersArrived.complete(Unit)
            }
            override fun callFailed(call: Call, ioe: java.io.IOException) {
                cancellationObserved.complete(call.isCanceled())
            }
        }).build()
        server.enqueue(MockResponse().setBody(success()).setBodyDelay(2, TimeUnit.SECONDS))
        val pending = async { OpenAiImageRecognizer(endpoint(), client).recognize(png()) }
        withTimeout(5_000) { headersArrived.await() }
        assertNotNull(server.takeRequest(5, TimeUnit.SECONDS))
        pending.cancel()
        assertTrue(runCatching { pending.await() }.exceptionOrNull() is CancellationException)
        assertEquals(true, withTimeout(5_000) { cancellationObserved.await() })
    }

    @Test
    fun timesOutWhenResponseHeadersArriveButNoBodyByteArrives() = runBlocking {
        val client = tls.client.newBuilder().protocols(listOf(Protocol.HTTP_1_1)).build()
        server.enqueue(MockResponse().setBody(success()).setBodyDelay(3, TimeUnit.SECONDS))
        val recognizer = OpenAiImageRecognizer(endpoint(), client, firstOutputTimeoutMillis = 2_000)
        val error = failure(recognizer)
        assertEquals(ImageRecognitionException.Reason.TIMEOUT, error.reason)
        assertSanitized(error, API_KEY)
    }

    @Test
    fun nonSuccessResponseDoesNotExposeErrorBodyOrCredentials() {
        val body = "sensitive provider diagnostic: $API_KEY"
        server.enqueue(MockResponse().setResponseCode(401).setBody(body))
        val error = failure()
        assertEquals(ImageRecognitionException.Reason.HTTP_ERROR, error.reason)
        assertEquals(401, error.statusCode)
        assertSanitized(error, API_KEY, body)
    }

    @Test
    fun malformedAndNonStringResponsesExposeNoBodyOrDecoderCause() {
        listOf("provider-private $API_KEY", success("42"), success("null"), success("\"   \""),
            "{'choices':[]}", "/*comment*/${success()}", "${success()} trailing").forEach { body ->
            server.enqueue(MockResponse().setBody(body))
            val error = failure()
            assertEquals(ImageRecognitionException.Reason.INVALID_RESPONSE, error.reason)
            assertSanitized(error, API_KEY, body)
        }
    }

    @Test
    fun acceptsEscapedStringsAndRejectsDeeplyNestedJsonWithoutExposingTheBody() = runBlocking {
        val escaped = success("\"\\\"quoted\\\" \\\\ \\u007b\"")
        server.enqueue(MockResponse().setBody(escaped))
        assertEquals("\"quoted\" \\ {", OpenAiImageRecognizer(endpoint(), tls.client).recognize(png()))

        val deeplyNested = "{".repeat(100_000) + "0" + "}".repeat(100_000)
        server.enqueue(MockResponse().setBody(deeplyNested))
        val error = failure()
        assertEquals(ImageRecognitionException.Reason.INVALID_RESPONSE, error.reason)
        assertSanitized(error, API_KEY, deeplyNested)
    }

    @Test
    fun rejectsOversizeChunkedBodyEvenWhenItContainsValidResponseJson() {
        server.enqueue(MockResponse().setChunkedBody(success() + " ".repeat(256 * 1024), 1024))
        assertEquals(ImageRecognitionException.Reason.RESPONSE_TOO_LARGE, failure().reason)
    }

    @Test
    fun rejectsEmptyOversizeOrUnsupportedImagesBeforeNetwork() {
        listOf(
            ImagePayload("image/png", byteArrayOf()),
            ImagePayload("image/png", ByteArray(8 * 1024 * 1024 + 1)),
            ImagePayload("image/svg+xml", byteArrayOf(42)),
        ).forEach { image ->
            assertEquals(ImageRecognitionException.Reason.INVALID_IMAGE, failure(image = image).reason)
        }
        assertEquals(0, server.requestCount)
    }

    private fun endpointUrl() = server.url(PATH).toString()
    private fun endpoint() = ImageEndpoint(endpointUrl(), API_KEY, MODEL)
    private fun png() = ImagePayload("image/png", Base64.getDecoder().decode(PNG))
    private fun success(content: String = "\"Study group at 15:00\"") =
        """{"choices":[{"message":{"content":$content}}]}"""

    private fun failure(
        recognizer: ImageRecognizer = OpenAiImageRecognizer(endpoint(), tls.client),
        image: ImagePayload = png(),
    ): ImageRecognitionException = assertThrows(ImageRecognitionException::class.java) {
        runBlocking { recognizer.recognize(image) }
    }

    private fun assertSanitized(error: Throwable, vararg forbidden: String) {
        forbidden.filter { it.isNotEmpty() }.forEach { assertFalse(error.toString().contains(it)) }
        assertNull(error.cause)
        assertTrue(error.suppressed.isEmpty())
    }

    /** Local HTTPS, with default hostname verification and trust limited to this in-memory certificate. */
    private class TestTls {
        private val serverContext: SSLContext
        val client: OkHttpClient

        init {
            val pair = KeyPairGenerator.getInstance("EC").apply { initialize(256) }.generateKeyPair()
            val algorithm = AlgorithmIdentifier(X9ObjectIdentifiers.ecdsa_with_SHA256)
            val name = X500Name("CN=localhost")
            val timestamp = System.currentTimeMillis()
            val tbs = V3TBSCertificateGenerator().apply {
                setSerialNumber(org.bouncycastle.asn1.ASN1Integer(BigInteger.ONE))
                setSignature(algorithm)
                setIssuer(name)
                setSubject(name)
                setStartDate(Time(Date(timestamp - 60_000)))
                setEndDate(Time(Date(timestamp + 3_600_000)))
                setSubjectPublicKeyInfo(SubjectPublicKeyInfo.getInstance(pair.public.encoded))
                setExtensions(ExtensionsGenerator().apply {
                    // MockWebServer may advertise a loopback IP instead of the DNS name on Windows.
                    addExtension(Extension.subjectAlternativeName, false, GeneralNames(arrayOf(
                        GeneralName(GeneralName.dNSName, "localhost"),
                        GeneralName(GeneralName.iPAddress, "127.0.0.1"),
                        GeneralName(GeneralName.iPAddress, "::1"),
                    )))
                }.generate())
            }.generateTBSCertificate()
            val signature = Signature.getInstance("SHA256withECDSA").run {
                initSign(pair.private)
                update(tbs.encoded)
                sign()
            }
            val der = DERSequence(arrayOf(tbs, algorithm, DERBitString(signature))).encoded
            val cert = CertificateFactory.getInstance("X.509").generateCertificate(ByteArrayInputStream(der))
            val store = KeyStore.getInstance("PKCS12").apply { load(null, null) }
            val password = charArrayOf()
            store.setKeyEntry("server", pair.private, password, arrayOf(cert))
            val keyManager = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply {
                init(store, password)
            }
            serverContext = SSLContext.getInstance("TLS").apply { init(keyManager.keyManagers, null, null) }
            val trust = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply {
                init(KeyStore.getInstance("PKCS12").apply {
                    load(null, null)
                    setCertificateEntry("localhost", cert)
                })
            }.trustManagers.single() as X509TrustManager
            val context = SSLContext.getInstance("TLS").apply { init(null, arrayOf(trust), null) }
            client = OkHttpClient.Builder().sslSocketFactory(context.socketFactory, trust).build()
        }

        fun startServer() = MockWebServer().apply {
            useHttps(serverContext.socketFactory, false)
            start()
        }
    }

    private companion object {
        const val PATH = "/v1/chat/completions"
        const val API_KEY = "sk-image-test-fixture"
        const val MODEL = "vision-fixture"
        const val PNG = "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+a0fkAAAAASUVORK5CYII="
    }
}
