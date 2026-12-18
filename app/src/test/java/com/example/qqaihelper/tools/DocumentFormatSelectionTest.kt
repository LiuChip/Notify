package com.example.qqaihelper.tools

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DocumentFormatSelectionTest {
    @Test fun knownFormatCanBeResolvedFromMimeOrName() {
        assertEquals(DocumentFormat.PDF, DocumentFormat.forMimeType("application/pdf"))
        assertEquals(DocumentFormat.XLSX, DocumentFormat.forExtension(".XLSX"))
        assertEquals("course", DocumentFormat.extensionFromDisplayName("weekly.COURSE"))
    }

    @Test fun displayNameExtensionRejectsMissingOrUnsafeSuffix() {
        assertNull(DocumentFormat.extensionFromDisplayName("no-extension"))
        assertNull(DocumentFormat.extensionFromDisplayName("schedule.bad/../escape"))
        assertEquals("course", DocumentFormat.extensionFromDisplayName("folder\\schedule.course"))
    }
}
