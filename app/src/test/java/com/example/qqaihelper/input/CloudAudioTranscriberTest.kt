package com.example.qqaihelper.input

import android.net.Uri
import com.example.qqaihelper.ai.ModelUsageReport
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class CloudAudioTranscriberTest {
    private val uri = Uri.parse("content://audio/private-name.wav")
    private val endpoint = "https://speech.example/v1/audio/transcriptions"
    private val audio = "RIFF\u0024\u0000\u0000\u0000WAVE"

    @Test fun loopbackTranscriptionIncludesTheActualPortAndOmitsBlankAuthorization() { runBlocking {
        okhttp3.mockwebserver.MockWebServer().use { server ->
            server.enqueue(okhttp3.mockwebserver.MockResponse().setBody("""{"text":"device"}"""))
            val local = server.url("/v1/audio/transcriptions")
            val provider = CloudAudioTranscriber(local.toString(), "", "voice", { audio.byteInputStream() })
            assertEquals("http://${local.host}:${local.port}", provider.destination)
            assertEquals("device", provider.transcribe(uri))
            val request = server.takeRequest()
            assertEquals("/v1/audio/transcriptions", request.path)
            assertEquals(null, request.getHeader("Authorization"))
        }
    } }

    @Test fun uploadsValidatedAudioAndReturnsJsonText() { runBlocking {
        lateinit var request: okhttp3.Request
        lateinit var body: String
        val reports = mutableListOf<ModelUsageReport>()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            request = chain.request()
            val buffer = Buffer()
            checkNotNull(request.body).writeTo(buffer)
            body = buffer.readUtf8()
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                .code(200).message("OK").body("{\"text\":\"Team meeting\"}".toResponseBody()).build()
        }.build()
        val provider = CloudAudioTranscriber(
            endpoint, "test-key", "speech-model", { audio.byteInputStream() }, client, { reports += it },
        )
        assertEquals("Team meeting", provider.transcribe(uri))
        assertEquals(endpoint, request.url.toString())
        assertEquals("POST", request.method)
        assertEquals("Bearer test-key", request.header("Authorization"))
        assertTrue(body.contains("name=\"file\"; filename=\"audio.wav\""))
        assertTrue(body.contains(audio))
        assertTrue(body.contains("name=\"model\""))
        assertTrue(body.contains("\r\n\r\nspeech-model\r\n"))
        assertTrue(!body.contains("private-name"))
        assertEquals(1, reports.size)
        assertEquals(ModelUsageReport("speech-model", "audio_transcription", "cloud", true), reports.single())
    } }

    @Test fun failedCloudRequestIsRecordedWithoutTokenCounts() { runBlocking {
        val reports = mutableListOf<ModelUsageReport>()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(503).message("Unavailable").body("{}".toResponseBody()).build()
        }.build()
        val provider = CloudAudioTranscriber(
            endpoint, "test-key", "speech-model", { audio.byteInputStream() }, client, { reports += it },
        )

        assertTrue(runCatching { provider.transcribe(uri) }.exceptionOrNull() is IOException)
        assertEquals(ModelUsageReport("speech-model", "audio_transcription", "cloud", false), reports.single())
    } }

    @Test fun cancelledCloudRequestIsRecordedAfterItStarts() { runBlocking {
        val reports = mutableListOf<ModelUsageReport>()
        val requestStarted = CountDownLatch(1)
        val finishRequest = CountDownLatch(1)
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            requestStarted.countDown()
            check(finishRequest.await(2, TimeUnit.SECONDS))
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(200).message("OK").body("{\"text\":\"speech\"}".toResponseBody()).build()
        }.build()
        val provider = CloudAudioTranscriber(
            endpoint, "test-key", "speech-model", { audio.byteInputStream() }, client, { reports += it },
        )
        val request = async(Dispatchers.IO) { provider.transcribe(uri) }

        try {
            assertTrue("HTTP request should start", requestStarted.await(2, TimeUnit.SECONDS))
            request.cancelAndJoin()
            assertEquals(ModelUsageReport("speech-model", "audio_transcription", "cloud", false), reports.single())
        } finally {
            finishRequest.countDown()
            request.cancel()
        }
    } }

    @Test fun rejectsUnsupportedAudioBeforeNetworkCall() { runBlocking {
        val reports = mutableListOf<ModelUsageReport>()
        val client = OkHttpClient.Builder().addInterceptor { error("Unexpected HTTP request") }.build()
        val provider = CloudAudioTranscriber(
            endpoint, "test-key", "speech-model", { "text".byteInputStream() }, client, { reports += it },
        )
        assertTrue(runCatching { provider.transcribe(uri) }.exceptionOrNull() is IOException)
        assertTrue("audio validation is not a model request", reports.isEmpty())
    } }

    @Test fun displaysNormalizedDestinationIncludingNondefaultPort() {
        val provider = CloudAudioTranscriber(
            "https://SPEECH.example:8443/v1/audio/transcriptions", "test-key", "speech-model", { null }
        )
        assertEquals("speech.example:8443", provider.destination)
    }

    @Test fun invalidConfigurationIsNotAvailableAndDoesNotReadAudio() { runBlocking {
        for ((url, key) in listOf(
            "http://speech.example/transcribe" to "test-key",
            "https://user@speech.example/transcribe" to "test-key",
            "$endpoint#ignored" to "test-key",
            endpoint to "bad\nkey"
        )) {
            val provider = CloudAudioTranscriber(url, key, "speech-model", { error("Unexpected audio read") })
            assertEquals(null, provider.destination)
            assertTrue(runCatching { provider.transcribe(uri) }.exceptionOrNull() is IOException)
        }
    } }
}
