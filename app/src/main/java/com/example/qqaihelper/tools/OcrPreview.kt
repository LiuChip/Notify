package com.example.qqaihelper.tools

import java.io.Closeable

/** A text-only preview used from the input UI thread. */
internal class OcrPreview private constructor(
    private val documentUri: String,
    val text: String
) : Closeable {
    private var closed = false

    fun confirm(editedText: String): ConfirmedDocument? {
        if (closed || editedText.isBlank()) return null
        close()
        return ConfirmedDocument(editedText, documentUri)
    }

    override fun close() {
        closed = true
    }

    companion object {
        fun create(documentUri: String, text: String): OcrPreview? =
            if (text.isBlank()) null else OcrPreview(documentUri, text)
    }
}
