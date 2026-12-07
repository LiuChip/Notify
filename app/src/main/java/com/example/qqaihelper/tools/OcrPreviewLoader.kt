package com.example.qqaihelper.tools

import android.content.ContentResolver
import android.net.Uri
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeoutOrNull

/** Turns recognized image text into a preview without starting schedule analysis. */
internal class OcrPreviewLoader(
    private val recognize: suspend (Uri) -> String,
    private val timeoutMillis: Long = 90_000L
) {
    enum class Failure { INVALID_URI, NO_TEXT, TIMED_OUT, RECOGNITION_FAILED }

    class LoadException(val reason: Failure) : IOException(reason.name)

    suspend fun load(uri: Uri): OcrPreview {
        if (uri.scheme != ContentResolver.SCHEME_CONTENT || uri.authority.isNullOrBlank()) {
            throw LoadException(Failure.INVALID_URI)
        }
        val text = try {
            withTimeoutOrNull(timeoutMillis) { recognize(uri) }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            currentCoroutineContext().ensureActive()
            throw LoadException(Failure.RECOGNITION_FAILED)
        }
        currentCoroutineContext().ensureActive()
        if (text == null) throw LoadException(Failure.TIMED_OUT)
        return OcrPreview.create(uri.toString(), text) ?: throw LoadException(Failure.NO_TEXT)
    }
}
