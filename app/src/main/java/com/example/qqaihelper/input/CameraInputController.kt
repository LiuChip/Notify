package com.example.qqaihelper.input

import android.content.Context
import android.net.Uri

/** Owns one pending camera file until the result is handed off or discarded. */
internal class CameraInputController(context: Context, restoredName: String? = null) {
    private val store = CameraCaptureStore(context)

    var pendingName: String? = restoredName
        private set

    fun prepare(): Uri {
        check(pendingName == null) { "A camera capture is already pending" }
        val capture = store.create()
        pendingName = capture.name
        return capture.uri
    }

    fun complete(saved: Boolean): Result? {
        val name = pendingName ?: return null
        pendingName = null
        var transferred = false
        return try {
            val capture = if (saved) store.restoreNonEmpty(name) else null
            capture?.let { Result(it.uri) { store.discard(name) } }?.also { transferred = true }
        } finally {
            if (!transferred) store.discard(name)
        }
    }

    class Result internal constructor(val uri: Uri, private val discard: () -> Unit) : AutoCloseable {
        override fun close() = discard()
    }
}
