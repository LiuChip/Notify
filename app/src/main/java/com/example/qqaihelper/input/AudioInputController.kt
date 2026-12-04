package com.example.qqaihelper.input

import android.net.Uri
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.Closeable

sealed interface AudioInputState {
    data object Idle : AudioInputState
    data class Transcribing(val uri: Uri) : AudioInputState
    data class Preview(val uri: Uri, val text: String) : AudioInputState
    data class Analyzing(val uri: Uri, val text: String) : AudioInputState
    data class Failed(val uri: Uri, val message: String) : AudioInputState
}

/** Owns one fixed transcription → editable preview → explicit confirmation pipeline. */
class AudioInputController(
    private val transcriber: AudioTranscriber,
    private val analyzeConfirmedText: suspend (String) -> Unit,
    dispatcher: CoroutineDispatcher = Dispatchers.Main.immediate
) : Closeable {
    private val ownerJob = SupervisorJob()
    private val scope = CoroutineScope(ownerJob + dispatcher)
    private val _state = MutableStateFlow<AudioInputState>(AudioInputState.Idle)
    val state: StateFlow<AudioInputState> = _state.asStateFlow()

    private var generation = 0L
    private var transcriptionJob: Job? = null
    private var analysisJob: Job? = null
    private var closed = false

    @Synchronized
    fun requestTranscription(uri: Uri): Job? {
        if (closed) return null
        generation++
        val request = generation
        transcriptionJob?.cancel()
        analysisJob?.cancel()
        analysisJob = null
        _state.value = AudioInputState.Transcribing(uri)
        return scope.launch {
            try {
                val text = transcriber.transcribe(uri)
                synchronized(this@AudioInputController) {
                    if (request == generation && !closed) {
                        _state.value = if (text.isBlank()) AudioInputState.Failed(uri, "No speech was recognized")
                        else AudioInputState.Preview(uri, text)
                    }
                }
            } catch (cancelled: CancellationException) {
                synchronized(this@AudioInputController) {
                    if (request == generation && !closed) _state.value = AudioInputState.Idle
                }
                throw cancelled
            } catch (failure: Exception) {
                synchronized(this@AudioInputController) {
                    if (request == generation && !closed) {
                        _state.value = AudioInputState.Failed(uri, failure.message ?: "Transcription failed")
                    }
                }
            }
        }.also { transcriptionJob = it }
    }

    @Synchronized
    fun editPreview(text: String) {
        if (closed) return
        val current = _state.value as? AudioInputState.Preview ?: return
        _state.value = current.copy(text = text)
    }

    @Synchronized
    fun confirmPreview(): Job? {
        if (closed) return null
        val preview = _state.value as? AudioInputState.Preview ?: return null
        if (preview.text.isBlank()) return null
        generation++
        val request = generation
        _state.value = AudioInputState.Analyzing(preview.uri, preview.text)
        return scope.launch {
            try {
                analyzeConfirmedText(preview.text)
                synchronized(this@AudioInputController) {
                    if (request == generation && !closed) _state.value = AudioInputState.Idle
                }
            } catch (cancelled: CancellationException) {
                synchronized(this@AudioInputController) {
                    if (request == generation && !closed) _state.value = preview
                }
                throw cancelled
            } catch (failure: Exception) {
                synchronized(this@AudioInputController) {
                    if (request == generation && !closed) {
                        _state.value = AudioInputState.Failed(preview.uri, failure.message ?: "Analysis failed")
                    }
                }
            } finally {
                synchronized(this@AudioInputController) {
                    if (request == generation) analysisJob = null
                }
            }
        }.also { analysisJob = it }
    }

    @Synchronized
    fun cancel() {
        if (closed) return
        val current = _state.value
        generation++
        transcriptionJob?.cancel()
        transcriptionJob = null
        analysisJob?.cancel()
        analysisJob = null
        _state.value = when (current) {
            is AudioInputState.Analyzing -> AudioInputState.Preview(current.uri, current.text)
            is AudioInputState.Transcribing -> AudioInputState.Idle
            else -> current
        }
    }

    @Synchronized
    override fun close() {
        if (closed) return
        closed = true
        generation++
        transcriptionJob?.cancel()
        transcriptionJob = null
        analysisJob?.cancel()
        analysisJob = null
        _state.value = AudioInputState.Idle
        scope.cancel()
    }
}
