package com.example.qqaihelper.tools

import java.io.Closeable

internal data class ConfirmedDocument(val text: String, val documentUri: String)
internal data class PdfPreviewPage(val pageNumber: Int, val chunkIndex: Int, val text: String)
internal data class ConfirmedPdfPreview(val documentUri: String, val pages: List<PdfPreviewPage>) {
    fun toAnalysisChunks(): List<String> = pages.groupBy { it.chunkIndex }.values
        .filter { chunk -> chunk.any { it.text.isNotBlank() } }
        .map { chunk ->
            chunk.joinToString("\n\n") { page -> "## Page ${page.pageNumber}\n\n${page.text}" }
        }
}

/** Owns a local preview until the UI confirms or dismisses it. Use from a single thread. */
internal class DocumentPreviewSession(
    private val documentUri: String,
    private val preview: DocxPreview
) : Closeable {
    private var closed = false
    val markdown get() = preview.markdown
    val images get() = preview.images

    private val editedPdfPages = preview.chunks.flatMap { chunk ->
        chunk.pageTexts.mapIndexed { offset, text ->
            PdfPreviewPage(chunk.startPage + offset, chunk.index, text)
        }
    }.toMutableList()
    val pdfPages: List<PdfPreviewPage> = java.util.Collections.unmodifiableList(editedPdfPages)
    val pdfChunkCount get() = preview.chunks.size

    fun editPdfPage(position: Int, text: String) {
        if (!closed) editedPdfPages[position] = editedPdfPages[position].copy(text = text)
    }

    fun confirmPdf(): ConfirmedPdfPreview? {
        if (closed || pdfPages.isEmpty()) return null
        close()
        return ConfirmedPdfPreview(documentUri, pdfPages.toList())
    }

    fun confirm(editedText: String): ConfirmedDocument? {
        if (closed || pdfPages.isNotEmpty() || editedText.isBlank()) return null
        close()
        return ConfirmedDocument(editedText, documentUri)
    }

    override fun close() {
        if (closed) return
        preview.close()
        closed = true
    }
}
