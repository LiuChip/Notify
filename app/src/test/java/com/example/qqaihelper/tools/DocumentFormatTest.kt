package com.example.qqaihelper.tools

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DocumentFormatTest {
    @Test fun routesOnlySupportedDocumentTypes() {
        val supported = mapOf(
            "application/pdf" to DocumentFormat.PDF,
            "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet" to DocumentFormat.XLSX,
            "application/vnd.openxmlformats-officedocument.wordprocessingml.document" to DocumentFormat.DOCX
        )
        assertEquals(supported.keys, DocumentFormat.pickerMimeTypes().toSet())
        supported.forEach { (mime, format) -> assertEquals(format, DocumentFormat.forMimeType(mime)) }
        assertNull(DocumentFormat.forMimeType(null))
        assertNull(DocumentFormat.forMimeType("application/octet-stream"))
        assertNull(DocumentFormat.forMimeType("application/vnd.ms-excel"))
    }
}
