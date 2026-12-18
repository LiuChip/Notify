package com.example.qqaihelper.input

import android.net.Uri
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.io.Closeable

sealed interface AudioInputState {
    data object Idle : AudioInputState
    data class Transcribing(val uri: Uri) : AudioInputState
    data class Preview(val uri: Uri, val text: String) : AudioInputState
    data class Analyzing(val uri: Uri, val text: String) : AudioInputState
    data class Failed(val uri: Uri, val message: String) : AudioInputState
}

/**
 * Synchronous final effect of a prepared audio analysis. [commit] must complete atomically
 * before returning, without suspending, scheduling deferred writes, or re-entering the controller.
 * A persistence adapter that cannot meet this contract must provide its own transactional
 * invalidation protocol before it can be wired into this pipeline.
 */
fun interface PreparedAudioAnalysis {
    fun commit()
}

/**
 * Owns one fixed transcription → editable preview → explicit confirmation pipeline.
 * [prepareAnalysis] may suspend and may finish after cancellation. It must not persist results
 * or schedule persistence. Only the returned action may publish those effects. The final check
 * and commit are serialized with [cancel], [close], and request replacement. Cancelling a returned
 * [Job] prevents a commit if observed before the final check; it cannot roll back an admitted commit.
 * Use [cancel] to restore UI state immediately if a provider does not cooperate with cancellation.
 */
class AudioInputController(
    private val transcriber: AudioTranscriber,
    private val prepareAnalysis: suspend (String) -> PreparedAudioAnalysis,
    dispatcher: CoroutineDispatcher = Dispatchers.Main.immediate,
    private val transcriptionTimeoutMillis: Long = 60_000L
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
        cancelOwnedJobs()
        if (!isCurrent(request)) return null
        val job = scope.launch(start = CoroutineStart.LAZY) {
            try {
                synchronized(this@AudioInputController) {
                    ensureActive()
                    if (!isCurrent(request)) return@launch
                }
                val text = withTimeoutOrNull(transcriptionTimeoutMillis) { transcriber.transcribe(uri) }
                synchronized(this@AudioInputController) {
                    ensureActive()
                    if (isCurrent(request)) {
                        _state.value = when {
                            text == null -> AudioInputState.Failed(uri, "Transcription timed out")
                            text.isBlank() -> AudioInputState.Failed(uri, "No speech was recognized")
                            else -> AudioInputState.Preview(uri, text)
                        }
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                synchronized(this@AudioInputController) {
                    ensureActive()
                    if (isCurrent(request)) {
                        _state.value = AudioInputState.Failed(uri, failure.message ?: "Transcription failed")
                    }
                }
            }
        }
        transcriptionJob = job
        job.invokeOnCompletion { cause ->
            synchronized(this) {
                if (isCurrent(request) && transcriptionJob === job) {
                    transcriptionJob = null
                    if (cause is CancellationException && _state.value is AudioInputState.Transcribing) {
                        _state.value = AudioInputState.Idle
                    }
                }
            }
        }
        // An inline StateFlow collector can cancel or replace the request during publication.
        _state.value = AudioInputState.Transcribing(uri)
        if (isCurrent(request) && transcriptionJob === job) job.start()
        return job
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
        val job = scope.launch(start = CoroutineStart.LAZY) {
            try {
                synchronized(this@AudioInputController) {
                    ensureActive()
                    if (!isCurrent(request)) return@launch
                }
                val prepared = prepareAnalysis(preview.text)
                synchronized(this@AudioInputController) {
                    ensureActive()
                    if (isCurrent(request)) {
                        prepared.commit()
                        _state.value = AudioInputState.Idle
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                synchronized(this@AudioInputController) {
                    ensureActive()
                    if (isCurrent(request)) {
                        _state.value = AudioInputState.Failed(preview.uri, failure.message ?: "Analysis failed")
                    }
                }
            }
        }
        analysisJob = job
        job.invokeOnCompletion { cause ->
            synchronized(this) {
                if (isCurrent(request) && analysisJob === job) {
                    analysisJob = null
                    if (cause is CancellationException && _state.value is AudioInputState.Analyzing) {
                        _state.value = preview
                    }
                }
            }
        }
        _state.value = AudioInputState.Analyzing(preview.uri, preview.text)
        if (isCurrent(request) && analysisJob === job) job.start()
        return job
    }

    @Synchronized
    fun cancel() {
        if (closed) return
        val current = _state.value
        val cancellation = ++generation
        cancelOwnedJobs()
        if (!isCurrent(cancellation)) return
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
        cancelOwnedJobs()
        _state.value = AudioInputState.Idle
        scope.cancel()
    }

    // Called with the controller monitor held.
    private fun isCurrent(request: Long) = request == generation && !closed

    private fun cancelOwnedJobs() {
        val transcription = transcriptionJob
        val analysis = analysisJob
        // Cancellation may synchronously run provider cleanup that re-enters the controller.
        transcriptionJob = null
        analysisJob = null
        transcription?.cancel()
        analysis?.cancel()
    }
}
