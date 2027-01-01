package com.example.qqaihelper.input

import android.net.Uri
import com.example.qqaihelper.ai.ModelUsageCapture
import com.example.qqaihelper.ai.ModelUsageReport
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import com.example.qqaihelper.ai.OpenAiEndpoints
import com.example.qqaihelper.ai.directIfLocal
import com.example.qqaihelper.ai.isLocalHttp
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okio.buffer
import okio.source
import org.json.JSONException
import org.json.JSONObject

internal class CloudAudioTranscriber(
    endpoint: String,
    private val apiKey: String,
    private val model: String,
    private val openStream: (Uri) -> InputStream?,
    baseClient: OkHttpClient = DEFAULT_CLIENT,
    onUsage: ((ModelUsageReport) -> Unit)? = null,
) : AudioTranscriber {
    private val usage = ModelUsageCapture(model, "audio_transcription", false, onUsage)
    private val url = OpenAiEndpoints.parse(endpoint)?.takeIf {
        it.fragment == null && model.isNotBlank() &&
            (apiKey.isNotBlank() || (apiKey.isEmpty() && it.isLocalHttp)) &&
            apiKey.all { char -> char in '!'..'~' }
    }
    private val client = baseClient.newBuilder()
        .directIfLocal(url)
        .followRedirects(false)
        .followSslRedirects(false)
        .retryOnConnectionFailure(false)
        .callTimeout(60, TimeUnit.SECONDS)
        .build()

    val destination: String? = url?.let {
        val host = if (':' in it.host) "[${it.host}]" else it.host
        if (it.isLocalHttp) "http://$host:${it.port}"
        else if (it.port == 443) host else "$host:${it.port}"
    }

    override suspend fun transcribe(uri: Uri): String {
        val url = url ?: throw IOException("Invalid transcription endpoint, API key, or model")
        val (audio, format) = withContext(Dispatchers.IO) {
            val input = openStream(uri) ?: throw IOException("Unable to read audio file")
            input.source().buffer().use { source ->
                if (source.request(MAX_AUDIO_BYTES + 1)) throw IOException("Audio file exceeds 25 MB")
                ensureActive()
                val bytes = source.readByteArray()
                val detected = AudioFormat.detect(bytes.inputStream())
                    ?: throw IOException("Select a WAV or M4A audio file")
                bytes to detected
            }
        }
        val (name, contentType) = when (format) {
            AudioFormat.WAV -> "audio.wav" to "audio/wav"
            AudioFormat.M4A -> "audio.m4a" to "audio/mp4"
        }
        val multipart = MultipartBody.Builder().setType(MultipartBody.FORM)
            .addFormDataPart("model", model)
            .addFormDataPart("response_format", "json")
            .addFormDataPart("file", name, audio.toRequestBody(contentType.toMediaType()))
            .build()
        val request = Request.Builder().url(url)
            .apply { if (apiKey.isNotEmpty()) header("Authorization", "Bearer $apiKey") }
            .post(multipart).build()
        return usage.track {
            suspendCancellableCoroutine { continuation ->
                val call = client.newCall(request)
                continuation.invokeOnCancellation { call.cancel() }
                if (continuation.isActive) call.enqueue(object : Callback {
                    override fun onFailure(call: Call, e: IOException) {
                        continuation.resumeWithException(IOException("Transcription request failed"))
                    }

                    override fun onResponse(call: Call, response: Response) {
                        continuation.resumeWith(runCatching { response.use(::readTranscript) })
                    }
                })
            }
        }
    }

    private fun readTranscript(response: Response): String {
        if (!response.isSuccessful) throw IOException("Transcription service returned HTTP ${response.code}")
        val source = response.body?.source() ?: throw IOException("Transcription response is empty")
        if (source.request(MAX_RESPONSE_BYTES + 1)) throw IOException("Transcription response is too large")
        val text = try {
            JSONObject(source.readUtf8()).opt("text") as? String
        } catch (_: JSONException) {
            throw IOException("Transcription response is not valid JSON")
        }
        return text?.takeIf { it.isNotBlank() } ?: throw IOException("No speech was recognized")
    }

    private companion object {
        const val MAX_AUDIO_BYTES = 25_000_000L
        const val MAX_RESPONSE_BYTES = 1_000_000L
        val DEFAULT_CLIENT = OkHttpClient()
    }
}
