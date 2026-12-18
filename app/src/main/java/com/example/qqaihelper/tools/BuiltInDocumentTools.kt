package com.example.qqaihelper.tools

import android.content.res.AssetManager
import java.io.File

/** Registers fixed PDF/XLSX parsers from APK assets; user-generated tools never enter this path. */
internal class BuiltInDocumentTools(
    private val assets: AssetManager,
    private val repository: ToolRepository,
) {
    @Synchronized
    fun ensure(format: DocumentFormat): ToolRepository.Tool? {
        if (format !in SUPPORTED) return null
        val existing = repository.listByLru().singleOrNull { it.builtin && format.extension in it.extensions }
        if (existing != null) return existing
        val source = assets.open("tools/${format.scriptName}").bufferedReader(Charsets.UTF_8).use { it.readText() }
        require(source.isNotBlank() && source.toByteArray(Charsets.UTF_8).size <= MAX_SCRIPT_BYTES) {
            "Invalid bundled ${format.extension} converter"
        }
        val tool = repository.create(
            name = NAMES.getValue(format),
            extensions = listOf(format.extension),
            description = DESCRIPTIONS.getValue(format),
            source = source,
            builtin = true,
        )
        check(tool.status == ToolRepository.STATUS_NORMAL && File(tool.scriptPath).isFile)
        return tool
    }

    private companion object {
        val SUPPORTED = setOf(DocumentFormat.PDF, DocumentFormat.XLSX)
        val NAMES = mapOf(DocumentFormat.PDF to "Built-in PDF text extractor", DocumentFormat.XLSX to "Built-in XLSX table extractor")
        val DESCRIPTIONS = mapOf(
            DocumentFormat.PDF to "Extract bounded page-ordered PDF text and tables to Markdown.",
            DocumentFormat.XLSX to "Read bounded workbook sheets and tables into Markdown.",
        )
        const val MAX_SCRIPT_BYTES = 512 * 1024
    }
}
