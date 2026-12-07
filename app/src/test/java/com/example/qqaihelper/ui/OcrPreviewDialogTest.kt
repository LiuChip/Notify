package com.example.qqaihelper.ui

import android.content.Context
import android.os.Looper
import android.view.ContextThemeWrapper
import android.widget.EditText
import androidx.appcompat.app.AlertDialog
import androidx.test.core.app.ApplicationProvider
import com.example.qqaihelper.tools.ConfirmedDocument
import com.example.qqaihelper.tools.OcrPreview
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class OcrPreviewDialogTest {
    private val context = ContextThemeWrapper(ApplicationProvider.getApplicationContext<Context>(),
        com.google.android.material.R.style.Theme_Material3_DayNight_NoActionBar)
    private val uri = "content://test.images/calendar"

    @Test fun submitsOnlyNonblankEditedTextOnce() {
        val preview = checkNotNull(OcrPreview.create(uri, "Original"))
        val submitted = mutableListOf<ConfirmedDocument>()
        val dialog = showOcrPreviewDialog(context, preview, submitted::add)
        val input = checkNotNull(dialog.findViewById<EditText>(android.R.id.input))
        val confirm = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
        assertEquals("Original", input.text.toString())
        input.setText(" \n")
        assertFalse(confirm.isEnabled)
        assertTrue(submitted.isEmpty())
        input.setText("Reviewed")
        assertTrue(confirm.isEnabled)
        confirm.performClick()
        confirm.performClick()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(listOf(ConfirmedDocument("Reviewed", uri)), submitted)
    }

    @Test fun dismissingClosesPreviewWithoutSubmitting() {
        val preview = checkNotNull(OcrPreview.create(uri, "Original"))
        val dialog = showOcrPreviewDialog(context, preview) { fail("Unexpected submission") }
        dialog.dismiss()
        shadowOf(Looper.getMainLooper()).idle()
        assertNull(preview.confirm("Reviewed"))
    }
}
