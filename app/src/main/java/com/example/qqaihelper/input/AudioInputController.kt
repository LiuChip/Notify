package com.example.qqaihelper.input

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.Closeable

sealed interface AudioInputState {
    data object Idle : AudioInputState
    data class Transcribing(val uri: String) : AudioInputState
    data class Preview(val uri: String, val text: String) : AudioInputState
    data class Failed(val uri: String, val message: String) : AudioInputState
}

/** Owns one fixed transcription → editable preview → explicit confirmation pipeline. */
class AudioInputController(
    private val transcriber: AudioTranscriber,
    private val analyzeConfirmedText: suspend (String) -> Unit,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
) : Closeable {
    private val _state = MutableStateFlow<AudioInputState>(AudioInputState.Idle)
    val state: StateFlow<AudioInputState> = _state.asStateFlow()

    private var generation = 0L
    private var transcriptionJob: Job? = null
    private var analysisJob: Job? = null
    private var analysisInProgress = false

    fun requestTranscription(uri: String): Job {
        generation++
        val request = generation
        transcriptionJob?.cancel()
        analysisJob?.cancel()
        analysisInProgress = false
        analysisJob = null
        _state.value = AudioInputState.Transcribing(uri)
        return scope.launch {
            try {
                val text = transcriber.transcribe(uri)
                if (request == generation) {
                    _state.value = if (text.isBlank()) AudioInputState.Failed(uri, "No speech was recognized")
                    else AudioInputState.Preview(uri, text)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                if (request == generation) {
                    _state.value = AudioInputState.Failed(uri, failure.message ?: "Transcription failed")
                }
            }
        }.also { transcriptionJob = it }
    }

    fun editPreview(text: String) {
        val current = _state.value as? AudioInputState.Preview ?: return
        _state.value = current.copy(text = text)
    }

    fun confirmPreview(): Job? {
        val preview = _state.value as? AudioInputState.Preview ?: return null
        if (analysisInProgress) return null
        if (preview.text.isBlank()) return null
        generation++
        val request = generation
        analysisInProgress = true
        return scope.launch {
            try {
                analyzeConfirmedText(preview.text)
                if (request == generation) _state.value = AudioInputState.Idle
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                if (request == generation) _state.value = AudioInputState.Failed(preview.uri, failure.message ?: "Analysis failed")
            } finally {
                analysisInProgress = false
            }
        }.also { analysisJob = it }
    }

    fun cancel() {
        generation++
        transcriptionJob?.cancel()
        transcriptionJob = null
        analysisJob?.cancel()
        analysisJob = null
        analysisInProgress = false
        _state.value = AudioInputState.Idle
    }

    override fun close() {
        cancel()
        scope.coroutineContext[Job]?.cancel()
    }
}
