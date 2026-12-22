package com.example.qqaihelper.input

import android.content.Context
import android.media.MediaRecorder
import com.example.qqaihelper.security.CapabilityPolicy
import com.example.qqaihelper.security.SystemAccess
import java.io.File
import java.io.IOException

/** Owns short, app-private M4A recordings; callers must stop/cancel on lifecycle exit. */
internal class AudioRecordingController(
    private val cacheDirectory: File,
    private val hasRecordPermission: () -> Boolean,
    private val recorderFactory: (File) -> Recorder
) {
    interface Recorder {
        fun start()
        fun stop()
        fun release()
    }

    private var activeRecorder: Recorder? = null
    private var activeFile: File? = null
    val isRecording: Boolean get() = activeRecorder != null

    @Synchronized
    fun start(): File {
        check(!isRecording) { "Recording is already active" }
        if (!hasRecordPermission()) throw SecurityException("Microphone permission was not granted")
        if (!cacheDirectory.exists() && !cacheDirectory.mkdirs()) throw IOException("Unable to create recording storage")
        if (!cacheDirectory.isDirectory || java.nio.file.Files.isSymbolicLink(cacheDirectory.toPath())) {
            throw IOException("Invalid recording storage")
        }
        val file = File.createTempFile("audio-", ".m4a", cacheDirectory.canonicalFile)
        val recorder = try { recorderFactory(file) } catch (failure: Exception) {
            file.delete()
            throw failure
        }
        try {
            recorder.start()
            activeFile = file
            activeRecorder = recorder
            return file
        } catch (failure: Exception) {
            runCatching { recorder.release() }
            file.delete()
            throw IOException("Unable to start audio recording", failure)
        }
    }

    @Synchronized
    fun stop(): File {
        val recorder = activeRecorder ?: throw IllegalStateException("No active recording")
        val file = checkNotNull(activeFile)
        activeRecorder = null
        activeFile = null
        try {
            recorder.stop()
            if (!file.isFile || file.length() <= 0) throw IOException("Recording is empty")
            return file
        } catch (failure: Exception) {
            file.delete()
            throw IOException("Audio recording failed", failure)
        } finally {
            runCatching { recorder.release() }
        }
    }

    @Synchronized
    fun cancel() {
        val recorder = activeRecorder
        val file = activeFile
        activeRecorder = null
        activeFile = null
        runCatching { recorder?.stop() }
        runCatching { recorder?.release() }
        file?.delete()
    }

    companion object {
        fun platform(context: Context, access: CapabilityPolicy = CapabilityPolicy.android(context)): AudioRecordingController = AudioRecordingController(
            cacheDirectory = File(context.cacheDir, "audio-recordings"),
            hasRecordPermission = { access.system(SystemAccess.MICROPHONE) },
            recorderFactory = { file ->
                @Suppress("DEPRECATION")
                val recorder = if (android.os.Build.VERSION.SDK_INT >= 31) MediaRecorder(context) else MediaRecorder()
                try {
                    recorder.setAudioSource(MediaRecorder.AudioSource.MIC)
                    recorder.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
                    recorder.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
                    recorder.setAudioSamplingRate(16_000)
                    recorder.setAudioEncodingBitRate(64_000)
                    recorder.setMaxFileSize(25_000_000L)
                    recorder.setOutputFile(file.absolutePath)
                    object : Recorder {
                        override fun start() { recorder.prepare(); recorder.start() }
                        override fun stop() { recorder.stop() }
                        override fun release() { recorder.release() }
                    }
                } catch (failure: Exception) {
                    runCatching { recorder.release() }
                    throw failure
                }
            }
        )
    }
}
