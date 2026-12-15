package com.example.qqaihelper.input

import com.example.qqaihelper.ai.ImageEndpoint
import com.example.qqaihelper.ai.ImagePayload
import com.example.qqaihelper.ai.ImageRecognizer
import com.example.qqaihelper.ai.ImageRecognitionException
import com.example.qqaihelper.ai.ImageRecognitionException.Reason
import java.io.Closeable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

internal class ImageTicket private constructor() {
    companion object {
        fun issue() = ImageTicket()
    }
}

internal enum class ImageInputFailure {
    PREPARATION_FAILED, RECOGNITION_FAILED, EMPTY_RESULT, AUTH, ENDPOINT, UNSUPPORTED, BUSY, TIMEOUT, NETWORK
}

private fun ImageRecognitionException.safeFailure(): ImageInputFailure = when (reason) {
    Reason.INVALID_IMAGE -> ImageInputFailure.PREPARATION_FAILED
    Reason.INVALID_CONFIGURATION -> ImageInputFailure.ENDPOINT
    Reason.INVALID_RESPONSE -> ImageInputFailure.EMPTY_RESULT
    Reason.TIMEOUT -> ImageInputFailure.TIMEOUT
    Reason.TRANSPORT_ERROR -> ImageInputFailure.NETWORK
    Reason.RESPONSE_TOO_LARGE -> ImageInputFailure.RECOGNITION_FAILED
    Reason.HTTP_ERROR -> when (statusCode) {
        401, 403 -> ImageInputFailure.AUTH
        404, 405 -> ImageInputFailure.ENDPOINT
        400, 415, 422 -> ImageInputFailure.UNSUPPORTED
        429, 503 -> ImageInputFailure.BUSY
        408, 504 -> ImageInputFailure.TIMEOUT
        else -> ImageInputFailure.RECOGNITION_FAILED
    }
}

internal const val MAX_IMAGE_ROWS = 20
internal fun reviewedRows(text: CharSequence): List<String> = text.lineSequence()
    .map { it.trim() }.filter { it.isNotEmpty() }.take(MAX_IMAGE_ROWS + 1).toList()

internal sealed interface ImageInputState {
    val ticket: ImageTicket? get() = null

    data object Idle : ImageInputState
    data class AwaitingConsent(override val ticket: ImageTicket, val displayDestination: String) : ImageInputState
    data class Recognizing(override val ticket: ImageTicket) : ImageInputState
    data class Preview(override val ticket: ImageTicket, val text: String) : ImageInputState
    data class Failed(override val ticket: ImageTicket, val reason: ImageInputFailure) : ImageInputState
}

/**
 * View-owned. Call all commands on the main thread; [dispatcher] must serialize worker
 * continuations on that same owner thread. The preparer dispatches blocking local IO itself.
 * The recognizer factory must return an adapter bound to the exact given endpoint, without fallback.
 * [submitReviewedText] synchronously admits text to the normal analysis path. Return false only
 * when no analysis was started; a thrown exception leaves acceptance unknown and is not retryable.
 */
internal class ImageInputController(
    private val recognizerFor: (ImageEndpoint) -> ImageRecognizer,
    private val submitReviewedText: (String) -> Boolean,
    dispatcher: CoroutineDispatcher = Dispatchers.Main.immediate,
    private val submitReviewedRows: ((List<String>) -> Boolean)? = null,
) : Closeable {
    private class Selection(
        val ticket: ImageTicket,
        val endpoint: ImageEndpoint,
        val prepare: suspend () -> ImagePayload,
    )

    private val ownerJob = SupervisorJob()
    private val scope = CoroutineScope(ownerJob + dispatcher)
    private val mutableState = MutableStateFlow<ImageInputState>(ImageInputState.Idle)
    val state: StateFlow<ImageInputState> = mutableState.asStateFlow()

    private var pending: Selection? = null
    private var worker: Job? = null
    private var claimedPreview: ImageTicket? = null
    private var closed = false

    fun select(endpoint: ImageEndpoint, prepareSelectedImage: suspend () -> ImagePayload) {
        if (closed) return
        val selection = Selection(ImageTicket.issue(), endpoint, prepareSelectedImage)
        replace(ImageInputState.AwaitingConsent(selection.ticket, endpoint.displayDestination), selection)
    }

    fun allowUpload(ticket: ImageTicket) {
        if (closed) return
        val selection = pending?.takeIf { it.ticket === ticket } ?: return
        pending = null
        val running = ImageInputState.Recognizing(ticket)
        val job = scope.launch(start = CoroutineStart.LAZY) {
            var failure = ImageInputFailure.PREPARATION_FAILED
            try {
                ensureActive()
                if (state.value !== running) return@launch
                val payload = selection.prepare()
                ensureActive()
                if (state.value !== running) return@launch

                failure = ImageInputFailure.RECOGNITION_FAILED
                val recognizer = recognizerFor(selection.endpoint)
                ensureActive()
                if (state.value !== running) return@launch
                val text = recognizer.recognize(payload)
                ensureActive()
                complete(running, if (text.isBlank()) {
                    ImageInputState.Failed(ticket, ImageInputFailure.EMPTY_RESULT)
                } else {
                    ImageInputState.Preview(ticket, text)
                })
            } catch (cancelled: CancellationException) {
                complete(running, ImageInputState.Idle)
                throw cancelled
            } catch (error: ImageRecognitionException) {
                ensureActive()
                complete(running, ImageInputState.Failed(ticket, error.safeFailure()))
            } catch (_: Exception) {
                ensureActive()
                complete(running, ImageInputState.Failed(ticket, failure))
            }
        }
        worker = job
        mutableState.value = running
        // Publishing can synchronously re-enter through an immediate/unconfined collector.
        if (worker === job && state.value === running) job.start()
    }

    fun confirmPreview(ticket: ImageTicket, editedText: String, byLine: Boolean = false): Boolean {
        if (closed || editedText.isBlank()) return false
        val preview = state.value as? ImageInputState.Preview ?: return false
        if (preview.ticket !== ticket || claimedPreview === ticket) return false
        // Claim before calling out, without publishing an intermediate observable state.
        claimedPreview = ticket
        var accepted = true // An exception is not proof of rejection; fail closed against duplicates.
        try {
            accepted = if (byLine) {
                val rows = reviewedRows(editedText)
                rows.size in 2..MAX_IMAGE_ROWS && submitReviewedRows?.invoke(rows) == true
            } else submitReviewedText(editedText)
            return accepted
        } finally {
            if (state.value === preview) {
                if (accepted) replace(ImageInputState.Idle) else claimedPreview = null
            }
        }
    }

    fun cancel(ticket: ImageTicket) {
        if (!closed && state.value.ticket === ticket) replace(ImageInputState.Idle)
    }

    override fun close() {
        if (closed) return
        closed = true
        replace(ImageInputState.Idle)
        ownerJob.cancel()
    }

    private fun replace(next: ImageInputState, selection: Selection? = null) {
        val previousWorker = worker
        worker = null
        pending = selection
        claimedPreview = null
        mutableState.value = next
        // Only cancel the detached job; re-entrant commands may already own a different job.
        previousWorker?.cancel()
    }

    private fun complete(running: ImageInputState.Recognizing, next: ImageInputState) {
        if (state.value !== running) return
        worker = null
        mutableState.value = next
    }
}
