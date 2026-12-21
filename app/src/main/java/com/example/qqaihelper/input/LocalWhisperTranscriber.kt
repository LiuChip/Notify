package com.example.qqaihelper.input

import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import com.example.qqaihelper.ai.ModelUsageCapture
import com.example.qqaihelper.ai.ModelUsageReport
import java.io.IOException
import java.nio.ByteOrder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlin.coroutines.coroutineContext

/** Offline transcription with a pinned app-private model and Android's platform audio decoders. */
internal class LocalWhisperTranscriber(
    context: Context,
    private val modelStore: WhisperModelStore,
    onUsage: ((ModelUsageReport) -> Unit)? = null,
) : AudioTranscriber {
    private val appContext = context.applicationContext
    private val usage = ModelUsageCapture("whisper-base", "audio_transcription", true, onUsage)

    override suspend fun transcribe(uri: Uri): String = withContext(Dispatchers.IO) {
        val format = appContext.contentResolver.openInputStream(uri)?.use(AudioFormat::detect)
            ?: throw IOException("Select a valid WAV or M4A audio file")
        if (format !in setOf(AudioFormat.WAV, AudioFormat.M4A)) {
            throw IOException("Select a WAV or M4A audio file")
        }
        val model = modelStore.verifiedModel()
            ?: throw IOException("Import the verified Whisper base model in Settings")
        val samples = AndroidAudioPcmDecoder(appContext).decode(uri)
        coroutineContext.ensureActive()
        try {
            usage.track {
                NativeWhisper.transcribe(model.absolutePath, samples)
                    .takeIf(String::isNotBlank)
                    ?: throw IOException("No speech was recognized")
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: IOException) {
            throw failure
        } catch (_: Exception) {
            throw IOException("Local transcription failed")
        }
    }
}

internal object NativeWhisper {
    private val executor = newBoundedNativeExecutor("local-whisper")
    private val call = CancellableNativeCall<String>(
        executor = executor,
        createToken = ::createCancellationTokenNative,
        cancelToken = ::cancelNative,
        releaseToken = ::releaseCancellationTokenNative,
        nullResult = { IOException("Whisper could not decode the audio") },
    )

    init {
        System.loadLibrary("message_ai_whisper")
    }

    private external fun createCancellationTokenNative(): Long
    private external fun cancelNative(token: Long)
    private external fun releaseCancellationTokenNative(token: Long)
    private external fun transcribeNative(modelPath: String, samples: FloatArray, token: Long): String?

    suspend fun transcribe(modelPath: String, samples: FloatArray): String =
        call.run { token -> transcribeNative(modelPath, samples, token) }

}

/** Decodes supported containers and resamples/downmixes to Whisper's mono 16 kHz float input. */
internal class AndroidAudioPcmDecoder(private val context: Context) {
    suspend fun decode(uri: Uri): FloatArray {
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            extractor.setDataSource(context, uri, null)
            val track = (0 until extractor.trackCount).firstOrNull { index ->
                extractor.getTrackFormat(index).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
            } ?: throw IOException("No audio track found")
            val inputFormat = extractor.getTrackFormat(track)
            val durationUs = inputFormat.getLongOrNull(MediaFormat.KEY_DURATION)
            if (durationUs != null && durationUs !in 1..MAX_DURATION_US) {
                throw IOException("Audio duration exceeds ten minutes")
            }
            val mime = inputFormat.getString(MediaFormat.KEY_MIME) ?: throw IOException("Unsupported audio format")
            extractor.selectTrack(track)
            codec = MediaCodec.createDecoderByType(mime)
            codec.configure(inputFormat, null, null, 0)
            codec.start()

            var sampleRate: Int? = inputFormat.getIntegerOrNull(MediaFormat.KEY_SAMPLE_RATE)
            var channels: Int? = inputFormat.getIntegerOrNull(MediaFormat.KEY_CHANNEL_COUNT)
            var pcmEncoding = inputFormat.getIntegerOrNull(MediaFormat.KEY_PCM_ENCODING)
                ?: android.media.AudioFormat.ENCODING_PCM_16BIT
            var inputEnded = false
            var outputEnded = false
            val output = Pcm16kBuffer(MAX_OUTPUT_SAMPLES)
            val info = MediaCodec.BufferInfo()

            while (!outputEnded) {
                coroutineContext.ensureActive()
                if (!inputEnded) {
                    val inputIndex = codec.dequeueInputBuffer(CODEC_TIMEOUT_US)
                    if (inputIndex >= 0) {
                        val inputBuffer = codec.getInputBuffer(inputIndex)
                            ?: throw IOException("Audio decoder input unavailable")
                        val sampleSize = extractor.readSampleData(inputBuffer, 0)
                        if (sampleSize < 0) {
                            codec.queueInputBuffer(inputIndex, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputEnded = true
                        } else {
                            codec.queueInputBuffer(inputIndex, 0, sampleSize, extractor.sampleTime, 0)
                            extractor.advance()
                        }
                    }
                }
                val outputIndex = codec.dequeueOutputBuffer(info, CODEC_TIMEOUT_US)
                when {
                    outputIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        val decoded = codec.outputFormat
                        sampleRate = decoded.getIntegerOrNull(MediaFormat.KEY_SAMPLE_RATE)
                        channels = decoded.getIntegerOrNull(MediaFormat.KEY_CHANNEL_COUNT)
                        pcmEncoding = decoded.getIntegerOrNull(MediaFormat.KEY_PCM_ENCODING)
                            ?: android.media.AudioFormat.ENCODING_PCM_16BIT
                    }
                    outputIndex >= 0 -> {
                        val outputBuffer = codec.getOutputBuffer(outputIndex)
                        if (outputBuffer != null && info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                            val rate = sampleRate ?: throw IOException("Audio sample rate unavailable")
                            val channelCount = channels ?: throw IOException("Audio channel count unavailable")
                            if (rate !in MIN_SAMPLE_RATE..MAX_SAMPLE_RATE || channelCount !in 1..2) {
                                throw IOException("Unsupported audio stream format")
                            }
                            outputBuffer.position(info.offset)
                            outputBuffer.limit(info.offset + info.size)
                            output.append(outputBuffer.slice().order(ByteOrder.nativeOrder()), rate, channelCount, pcmEncoding)
                        }
                        outputEnded = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                        codec.releaseOutputBuffer(outputIndex, false)
                    }
                }
            }
            return output.toArray()
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (failure: IOException) {
            throw failure
        } catch (_: Exception) {
            throw IOException("Unable to decode audio")
        } finally {
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
            runCatching { extractor.release() }
        }
    }

    private fun MediaFormat.getIntegerOrNull(key: String): Int? =
        if (containsKey(key)) getInteger(key) else null

    private fun MediaFormat.getLongOrNull(key: String): Long? =
        if (containsKey(key)) getLong(key) else null

    private companion object {
        const val CODEC_TIMEOUT_US = 10_000L
        const val MAX_DURATION_US = 10L * 60 * 1_000_000
        const val MIN_SAMPLE_RATE = 8_000
        const val MAX_SAMPLE_RATE = 192_000
        const val MAX_OUTPUT_SAMPLES = 16_000 * 60 * 10
    }
}

/** Streaming linear resampler avoids buffering a potentially large decoded stereo stream. */
internal class Pcm16kBuffer(private val maxSamples: Int) {
    private var values = FloatArray(16_384)
    private var size = 0
    private var previous = 0f
    private var sourceIndex = -1L
    private var nextOutputPosition = 0.0
    private var sourceRate = 0

    fun append(buffer: java.nio.ByteBuffer, rate: Int, channels: Int, encoding: Int) {
        if (sourceRate == 0) sourceRate = rate
        require(sourceRate == rate) { "Audio sample rate changed during decode" }
        val bytesPerSample = when (encoding) {
            android.media.AudioFormat.ENCODING_PCM_FLOAT -> 4
            android.media.AudioFormat.ENCODING_PCM_16BIT -> 2
            else -> throw IOException("Unsupported decoded PCM encoding")
        }
        val frameBytes = bytesPerSample * channels
        if (buffer.remaining() % frameBytes != 0) throw IOException("Malformed decoded PCM frames")
        while (buffer.remaining() >= frameBytes) {
            var mono = 0f
            repeat(channels) {
                mono += when (encoding) {
                    android.media.AudioFormat.ENCODING_PCM_FLOAT -> buffer.float.coerceIn(-1f, 1f)
                    else -> buffer.short / 32768f
                }
            }
            mono /= channels
            sourceIndex++
            if (sourceIndex == 0L) {
                previous = mono
                add(mono)
                nextOutputPosition += rate.toDouble() / TARGET_RATE
                continue
            }
            while (nextOutputPosition <= sourceIndex) {
                val fraction = (nextOutputPosition - (sourceIndex - 1)).coerceIn(0.0, 1.0).toFloat()
                add(previous + (mono - previous) * fraction)
                nextOutputPosition += rate.toDouble() / TARGET_RATE
            }
            previous = mono
        }
    }

    fun toArray(): FloatArray {
        if (size == 0) throw IOException("Audio contains no samples")
        return values.copyOf(size)
    }

    private fun add(value: Float) {
        if (size >= maxSamples) throw IOException("Audio duration exceeds ten minutes")
        if (size == values.size) values = values.copyOf(minOf(maxSamples, values.size * 2))
        values[size++] = value
    }

    private companion object { const val TARGET_RATE = 16_000 }
}
