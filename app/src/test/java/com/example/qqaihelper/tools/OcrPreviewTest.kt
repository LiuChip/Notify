package com.example.qqaihelper.tools

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class OcrPreviewTest {
    @Test
    fun onlyEditedTextCanBeConfirmedAndOnlyOnce() {
        val uri = "content://test.images/calendar"
        val original = "\u5468\u4e00 09:00\n\u4f1a\u8bae"
        val preview = OcrPreview.create(uri, original)!!

        assertEquals(original, preview.text)
        assertNull(preview.confirm(" \n"))
        assertEquals(ConfirmedDocument("Monday 10:00", uri), preview.confirm("Monday 10:00"))
        assertNull(preview.confirm("Second attempt"))
    }

    @Test
    fun cancelledPreviewCannotBeConfirmed() {
        val preview = OcrPreview.create("content://test.images/calendar", "Monday 09:00")!!
        preview.close()
        assertNull(preview.confirm("Monday 10:00"))
    }

    @Test
    fun blankRecognitionDoesNotProducePreview() {
        assertNull(OcrPreview.create("content://test.images/calendar", "\n\t"))
    }
}
