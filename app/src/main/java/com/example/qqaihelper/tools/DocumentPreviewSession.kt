package com.example.qqaihelper.tools

import java.io.Closeable

internal data class ConfirmedDocument(val text: String, val documentUri: String)

/** Owns a local preview until the UI confirms or dismisses it. Use from a single thread. */
internal class DocumentPreviewSession(
    private val documentUri: String,
    private val preview: DocxPreview
) : Closeable {
    private var closed = false
    val markdown get() = preview.markdown
    val images get() = preview.images

    fun confirm(editedText: String): ConfirmedDocument? {
        if (closed || editedText.isBlank()) return null
        close()
        return ConfirmedDocument(editedText, documentUri)
    }

    override fun close() {
        if (closed) return
        preview.close()
        closed = true
    }
}
