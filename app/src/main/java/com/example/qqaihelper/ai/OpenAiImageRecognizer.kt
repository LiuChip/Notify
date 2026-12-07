package com.example.qqaihelper.ai

import java.io.IOException
import java.io.InterruptedIOException
import java.io.StringReader
import java.net.URI
import java.net.URISyntaxException
import java.util.Base64
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Authenticator
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.Response
import okio.BufferedSink
import org.json.JSONArray
import android.util.JsonReader
import android.util.JsonToken
import org.json.JSONObject
import com.example.qqaihelper.ai.ImageRecognitionException.Reason

/** Immutable snapshot: consent must display this instance and recognize using the same instance. */
class ImageEndpoint(url: String, apiKey: String, model: String) {
    private val requestUrl = url.toHttpUrlOrNull()?.takeIf {
        it.isHttps && it.fragment == null && !hasUserInfoOrInvalidSyntax(url)
    } ?: throw ImageRecognitionException(Reason.INVALID_CONFIGURATION)

    private val credential = apiKey.takeIf {
        it.length in 1..8192 && it.all { char -> char in '!'..'~' }
    } ?: throw ImageRecognitionException(Reason.INVALID_CONFIGURATION)

    internal val requestModel = model.takeIf { it.isNotBlank() && it.length <= 1024 }
        ?: throw ImageRecognitionException(Reason.INVALID_CONFIGURATION)

    val displayDestination: String = with(requestUrl) {
        val displayHost = if (':' in host) "[$host]" else host
        "$scheme://$displayHost:$port"
    }

    internal fun request(body: RequestBody): Request = Request.Builder()
        .url(requestUrl)
        .header("Authorization", "Bearer $credential")
        .post(body)
        .build()

    private fun hasUserInfoOrInvalidSyntax(url: String): Boolean = try {
        // Unlike HttpUrl, URI preserves explicitly empty userinfo (https://@host).
        val uri = URI(url)
        uri.rawAuthority == null || uri.rawUserInfo != null || '@' in uri.rawAuthority
    } catch (_: URISyntaxException) {
        true
    }
}

/** A staged, metadata-stripped image. Treat bytes as read-only while recognition is in flight. */
class ImagePayload(val mimeType: String, val bytes: ByteArray)

fun interface ImageRecognizer {
    suspend fun recognize(image: ImagePayload): String
}

/** Fixed messages only; do not attach exceptions that could carry provider or request data. */
class ImageRecognitionException internal constructor(val reason: Reason, val statusCode: Int? = null) :
    IOException(reason.message) {
    enum class Reason(internal val message: String) {
        INVALID_CONFIGURATION("Image model configuration is invalid"),
        INVALID_IMAGE("Image format or size is not supported"),
        HTTP_ERROR("Image model rejected the request"),
        TIMEOUT("Image recognition timed out"),
        TRANSPORT_ERROR("Image model transport failed"),
        RESPONSE_TOO_LARGE("Image model response is too large"),
        INVALID_RESPONSE("Image model returned no usable text"),
    }
}

class OpenAiImageRecognizer internal constructor(
    private val endpoint: ImageEndpoint,
    baseClient: OkHttpClient,
    callTimeoutMillis: Long = DEFAULT_CALL_TIMEOUT_MILLIS,
) : ImageRecognizer {
    constructor(endpoint: ImageEndpoint) : this(endpoint, DEFAULT_CLIENT)

    private val client = baseClient.newBuilder()
        .followRedirects(false)
        .followSslRedirects(false)
        .retryOnConnectionFailure(false)
        .authenticator(Authenticator.NONE)
        .proxyAuthenticator(Authenticator.NONE)
        .callTimeout(callTimeoutMillis, TimeUnit.MILLISECONDS)
        .build()

    override suspend fun recognize(image: ImagePayload): String {
        val request = withContext(Dispatchers.Default) {
            ensureActive()
            endpoint.request(imageBody(image))
        }
        return suspendCancellableCoroutine { continuation ->
            val call = client.newCall(request)
            continuation.invokeOnCancellation { call.cancel() }
            if (!continuation.isActive) return@suspendCancellableCoroutine
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    continuation.resumeWithException(sanitizedTransportError(e))
                }

                override fun onResponse(call: Call, response: Response) {
                    val transcript = try {
                        response.use { readTranscript(it) }
                    } catch (e: IOException) {
                        continuation.resumeWithException(sanitizedTransportError(e))
                        return
                    }
                    continuation.resume(transcript)
                }
            })
        }
    }

    private fun imageBody(image: ImagePayload): RequestBody {
        if (image.mimeType !in SUPPORTED_MIME_TYPES || image.bytes.size !in 1..MAX_IMAGE_BYTES) {
            throw ImageRecognitionException(Reason.INVALID_IMAGE)
        }
        val dataUrl = "data:${image.mimeType};base64,${Base64.getEncoder().encodeToString(image.bytes)}"
        val parts = JSONArray()
            .put(JSONObject().put("type", "text").put("text", INSTRUCTION))
            .put(JSONObject().put("type", "image_url").put("image_url", JSONObject().put("url", dataUrl)))
        val wireBytes = JSONObject().put("model", endpoint.requestModel)
            .put("messages", JSONArray().put(JSONObject().put("role", "user").put("content", parts)))
            .toString().toByteArray(Charsets.UTF_8)
        if (wireBytes.size > MAX_REQUEST_BYTES) throw ImageRecognitionException(Reason.INVALID_IMAGE)
        return object : RequestBody() {
            override fun contentType() = JSON_MEDIA_TYPE
            override fun contentLength() = wireBytes.size.toLong()
            // OkHttp can otherwise replay a POST in response to e.g. HTTP 503 Retry-After: 0.
            override fun isOneShot() = true
            override fun writeTo(sink: BufferedSink) { sink.write(wireBytes) }
        }
    }

    private fun readTranscript(response: Response): String {
        if (!response.isSuccessful) throw ImageRecognitionException(Reason.HTTP_ERROR, response.code)
        val body = response.body ?: throw ImageRecognitionException(Reason.INVALID_RESPONSE)
        val source = body.source()
        if (body.contentLength() > MAX_RESPONSE_BYTES || source.request(MAX_RESPONSE_BYTES + 1)) {
            throw ImageRecognitionException(Reason.RESPONSE_TOO_LARGE)
        }
        val json = source.readUtf8()
        val content = try {
            JsonReader(StringReader(json)).use { reader ->
                reader.isLenient = false
                var extracted: String? = null
                reader.beginObject()
                var depth = 1
                while (reader.hasNext()) {
                    when (reader.nextName()) {
                        "choices" -> {
                            expectToken(reader, JsonToken.BEGIN_ARRAY)
                            reader.beginArray(); depth++
                            if (reader.hasNext()) {
                                expectToken(reader, JsonToken.BEGIN_OBJECT)
                                reader.beginObject(); depth++
                                while (reader.hasNext()) {
                                    when (reader.nextName()) {
                                        "message" -> {
                                            expectToken(reader, JsonToken.BEGIN_OBJECT)
                                            reader.beginObject(); depth++
                                            while (reader.hasNext()) {
                                                if (reader.nextName() == "content") {
                                                    extracted = if (reader.peek() == JsonToken.STRING) reader.nextString() else {
                                                        skipValue(reader, depth)
                                                        null
                                                    }
                                                } else skipValue(reader, depth)
                                            }
                                            reader.endObject(); depth--
                                        }
                                        else -> skipValue(reader, depth)
                                    }
                                }
                                reader.endObject(); depth--
                                while (reader.hasNext()) skipValue(reader, depth)
                            }
                            reader.endArray(); depth--
                        }
                        else -> skipValue(reader, depth)
                    }
                }
                reader.endObject()
                if (reader.peek() != JsonToken.END_DOCUMENT) throw IllegalStateException()
                extracted
            }
        } catch (_: Exception) {
            null
        }
        return content?.takeIf { it.isNotBlank() } ?: throw ImageRecognitionException(Reason.INVALID_RESPONSE)
    }

    private fun expectToken(reader: JsonReader, expected: JsonToken) {
        if (reader.peek() != expected) throw IllegalStateException()
    }

    /** Consume any untrusted member iteratively, rejecting nesting before recursing. */
    private fun skipValue(reader: JsonReader, parentDepth: Int) {
        when (reader.peek()) {
            JsonToken.BEGIN_ARRAY -> {
                if (parentDepth >= MAX_JSON_NESTING) throw IllegalStateException()
                reader.beginArray()
                skipContainer(reader, JsonToken.END_ARRAY, parentDepth + 1)
            }
            JsonToken.BEGIN_OBJECT -> {
                if (parentDepth >= MAX_JSON_NESTING) throw IllegalStateException()
                reader.beginObject()
                skipContainer(reader, JsonToken.END_OBJECT, parentDepth + 1)
            }
            JsonToken.STRING -> reader.nextString()
            JsonToken.NUMBER -> reader.nextString()
            JsonToken.BOOLEAN -> reader.nextBoolean()
            JsonToken.NULL -> reader.nextNull()
            else -> throw IllegalStateException()
        }
    }

    private fun skipContainer(reader: JsonReader, end: JsonToken, depth: Int) {
        val objectContainer = end == JsonToken.END_OBJECT
        while (reader.hasNext()) {
            if (objectContainer) reader.nextName()
            skipValue(reader, depth)
        }
        if (objectContainer) reader.endObject() else reader.endArray()
    }

    private fun sanitizedTransportError(error: IOException): ImageRecognitionException = when (error) {
        // Copy only the typed reason/status: use/close can attach a diagnostic as a suppressed exception.
        is ImageRecognitionException -> ImageRecognitionException(error.reason, error.statusCode)
        is InterruptedIOException -> ImageRecognitionException(Reason.TIMEOUT)
        else -> ImageRecognitionException(Reason.TRANSPORT_ERROR)
    }

    companion object {
        const val MAX_IMAGE_BYTES = 8 * 1024 * 1024

        private const val MAX_REQUEST_BYTES = 12 * 1024 * 1024
        private const val MAX_RESPONSE_BYTES = 256 * 1024L
        private const val MAX_JSON_NESTING = 64
        private const val DEFAULT_CALL_TIMEOUT_MILLIS = 60_000L
        private const val INSTRUCTION = "Extract only the visible date, time, place, title and relevant source text from this image. " +
            "Preserve uncertainty and do not invent missing details. Return plain text."
        private val SUPPORTED_MIME_TYPES = setOf("image/jpeg", "image/png", "image/webp")
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
        private val DEFAULT_CLIENT = OkHttpClient()
    }
}
