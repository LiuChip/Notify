package com.example.qqaihelper.tools

import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Test

class DocumentPreviewSessionTest {
    @Test
    fun confirmedPdfKeepsParserChunkBoundariesForAnalysis() {
        val workspace = Files.createTempDirectory("pdf-chunks-").toFile()
        try {
            val preview = DocxPreview(
                markdown = "unused", images = emptyList(), workspace = workspace,
                chunks = listOf(
                    PdfChunk(1, 1, 2, File(workspace, "c1.json"), "one\ntwo", listOf("one", "two")),
                    PdfChunk(2, 3, 3, File(workspace, "c2.json"), "three", listOf("three"))
                )
            )
            val confirmed = checkNotNull(DocumentPreviewSession("content://pdf", preview).confirmPdf())

            assertEquals(
                listOf("## Page 1\n\none\n\n## Page 2\n\ntwo", "## Page 3\n\nthree"),
                confirmed.toAnalysisChunks()
            )
        } finally {
            workspace.deleteRecursively()
        }
    }

    @Test
    fun confirmedPdfRequiresSomeTextForAnalysis() {
        val workspace = Files.createTempDirectory("pdf-empty-").toFile()
        try {
            val preview = DocxPreview(
                markdown = "unused", images = emptyList(), workspace = workspace,
                chunks = listOf(PdfChunk(1, 1, 2, File(workspace, "c.json"), "pages", listOf(" ", "\n")))
            )
            val confirmed = checkNotNull(DocumentPreviewSession("content://pdf", preview).confirmPdf())
            assertEquals(emptyList<String>(), confirmed.toAnalysisChunks())
        } finally {
            workspace.deleteRecursively()
        }
    }

    @Test
    fun confirmedPdfPreviewUsesEditedPagesInPageOrder() {
        val workspace = Files.createTempDirectory("pdf-confirmed-").toFile()
        try {
            val preview = DocxPreview(
                markdown = "unused",
                images = emptyList(),
                workspace = workspace,
                chunks = listOf(
                    PdfChunk(
                        index = 1,
                        startPage = 1,
                        endPage = 2,
                        file = File(workspace, "chunk-0001.json"),
                        text = "Original one\n\nOriginal two",
                        pageTexts = listOf("Edited one", "")
                    ),
                    PdfChunk(
                        index = 2,
                        startPage = 3,
                        endPage = 3,
                        file = File(workspace, "chunk-0002.json"),
                        text = "Original three",
                        pageTexts = listOf("Edited three")
                    )
                )
            )
            val session = DocumentPreviewSession("content://test/pdf", preview)
            session.editPdfPage(1, "Edited two")
            val confirmed = checkNotNull(session.confirmPdf())

            assertEquals(
                listOf(
                    "## Page 1\n\nEdited one\n\n## Page 2\n\nEdited two",
                    "## Page 3\n\nEdited three"
                ),
                confirmed.toAnalysisChunks()
            )
        } finally {
            workspace.deleteRecursively()
        }
    }
}
