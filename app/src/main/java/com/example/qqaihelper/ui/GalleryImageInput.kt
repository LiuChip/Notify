package com.example.qqaihelper.ui

import android.content.Context
import android.net.Uri
import android.widget.EditText
import androidx.appcompat.app.AlertDialog
import com.example.qqaihelper.R
import com.example.qqaihelper.ai.ImageEndpoint
import com.example.qqaihelper.ai.ImagePayload
import com.example.qqaihelper.ai.ImageRecognizer
import com.example.qqaihelper.input.CameraInputController
import com.example.qqaihelper.input.ImageInputController
import com.example.qqaihelper.input.ImageInputState
import com.example.qqaihelper.input.snapshotGalleryImage
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.InputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Main-thread, view-owned bridge from one private image snapshot to the two UI confirmations. */
internal class GalleryImageInput(
    private val context: Context,
    scope: CoroutineScope,
    private val privateDirectory: File,
    private val resolveEndpoint: () -> ImageEndpoint?,
    private val openSource: (Uri) -> InputStream?,
    private val preparePayload: (InputStream) -> ImagePayload,
    recognizerFor: (ImageEndpoint) -> ImageRecognizer,
    submitText: (String) -> Boolean,
    private val showFailure: (Int) -> Unit,
    private val openSettings: () -> Unit,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) : Closeable {
    private val controller = ImageInputController(recognizerFor, submitText)
    private val scope = scope
    private var acquisition: Job? = null
    private var snapshot: File? = null
    private var closed = false
    internal var dialog: AlertDialog? = null
        private set
    // StateFlow can conflate transitions. Ignore any delivery that is no longer current.
    private val rendering = scope.launch {
        controller.state.collect { state ->
            if (!closed && controller.state.value === state) render(state)
        }
    }

    fun select(uri: Uri) = selectSource(uri, null)

    /** Takes ownership even when the view is closed or configuration is unavailable. */
    fun selectCapture(capture: CameraInputController.Result) = selectSource(capture.uri, capture)

    private fun selectSource(uri: Uri, capture: CameraInputController.Result?) {
        var jobOwnsCapture = false
        try {
            if (closed || uri.scheme != "content") return
            resetSelection()
            val endpoint = resolveEndpoint() ?: run {
                showProblem(R.string.image_model_unavailable)
                return
            }
            val job = acquire(uri, endpoint)
            // A lazy job can be cancelled before its body starts. Keep the original until
            // copying has returned (including cancellation), but never require body entry to clean it.
            if (capture != null) job.invokeOnCompletion { capture.close() }
            jobOwnsCapture = true
            acquisition = job
            job.start()
        } finally {
            if (!jobOwnsCapture) capture?.close()
        }
    }

    fun cancelSelection() {
        if (!closed) resetSelection()
    }

    private fun acquire(uri: Uri, endpoint: ImageEndpoint): Job =
        scope.launch(start = CoroutineStart.LAZY) {
            var unstaged: File? = null
            try {
                withContext(io) {
                    // Record ownership before returning across a cancellable dispatcher boundary.
                    unstaged = snapshotGalleryImage(privateDirectory, checkActive = { ensureActive() }) {
                        openSource(uri)
                    }
                }
                ensureActive()
                val file = checkNotNull(unstaged)
                snapshot = file
                unstaged = null
                controller.select(endpoint) {
                    withContext(io) { file.inputStream().use(preparePayload) }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: IOException) {
                if (isActive && !closed) showFailure(R.string.image_read_failed)
            } catch (_: SecurityException) {
                if (isActive && !closed) showFailure(R.string.image_read_failed)
            } finally {
                unstaged?.delete()
            }
        }

    private fun render(state: ImageInputState) {
        dismissDialog()
        if (state !is ImageInputState.AwaitingConsent && state !is ImageInputState.Recognizing) {
            releaseSnapshot()
        }
        when (state) {
            ImageInputState.Idle -> Unit
            is ImageInputState.Recognizing -> Unit
            is ImageInputState.Failed -> showProblem(
                when (state.reason) {
                    com.example.qqaihelper.input.ImageInputFailure.PREPARATION_FAILED -> R.string.image_read_failed
                    else -> R.string.image_recognition_failed
                }
            )
            is ImageInputState.AwaitingConsent -> {
                val consent = AlertDialog.Builder(context)
                    .setTitle(R.string.image_upload_title)
                    .setMessage(context.getString(R.string.image_upload_destination, state.displayDestination))
                    .setPositiveButton(R.string.image_upload_confirm, null)
                    .setNegativeButton(android.R.string.cancel, null)
                    .show()
                track(consent) { controller.cancel(state.ticket) }
                consent.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                    if (!closed && dialog === consent && controller.state.value === state) {
                        // Detach old dismissal before publishing Recognizing (which may render inline).
                        dismissDialog()
                        controller.allowUpload(state.ticket)
                    }
                }
            }
            is ImageInputState.Preview -> {
                val edit = EditText(context).apply {
                    id = android.R.id.edit
                    inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE
                    setText(state.text)
                    minLines = 3
                }
                val review = AlertDialog.Builder(context)
                    .setTitle(R.string.image_review_title)
                    .setView(edit)
                    .setPositiveButton(R.string.image_review_confirm, null)
                    .setNegativeButton(android.R.string.cancel, null)
                    .show()
                track(review) { controller.cancel(state.ticket) }
                review.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                    if (!closed && dialog === review && controller.confirmPreview(state.ticket, edit.text.toString())) {
                        if (dialog === review) dismissDialog()
                    }
                }
            }
        }
    }

    private fun showProblem(message: Int) {
        showFailure(message)
        val problem = AlertDialog.Builder(context)
            .setMessage(message)
            .setPositiveButton(R.string.image_open_settings) { clicked, _ ->
                if (!closed && dialog === clicked) openSettings()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
        track(problem) {}
    }

    private fun track(current: AlertDialog, onDismiss: () -> Unit) {
        dialog = current
        current.setOnDismissListener {
            if (dialog === current) {
                dialog = null
                onDismiss()
            }
        }
    }

    private fun dismissDialog() {
        val old = dialog
        dialog = null
        old?.setOnDismissListener(null)
        old?.dismiss()
    }

    private fun releaseSnapshot() {
        // Android unlink does not invalidate an already-open fd. If a cancelled decode has
        // not opened it yet, its open can fail but the cancelled ticket cannot publish.
        snapshot?.delete()
        snapshot = null
    }

    private fun resetSelection() {
        acquisition?.cancel()
        acquisition = null
        dismissDialog()
        controller.state.value.ticket?.let(controller::cancel)
        releaseSnapshot()
    }

    override fun close() {
        if (closed) return
        closed = true
        rendering.cancel()
        resetSelection()
        controller.close()
    }
}
