package com.example.qqaihelper.ui

import android.content.Context
import android.os.Looper
import android.view.ContextThemeWrapper
import android.widget.EditText
import androidx.appcompat.app.AlertDialog
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AudioTranscriptPreviewTest {
    private val context = ContextThemeWrapper(ApplicationProvider.getApplicationContext<Context>(),
        com.google.android.material.R.style.Theme_Material3_DayNight_NoActionBar)

    @Test fun onlyNonblankEditedTextCanBeSubmitted() {
        val submitted = mutableListOf<String>()
        val dialog = showAudioTranscriptPreview(context, "Original", submitted::add)
        val input = checkNotNull(dialog.findViewById<EditText>(android.R.id.input))
        assertEquals("Original", input.text.toString())
        val confirm = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
        input.setText(" \n ")
        assertFalse(confirm.isEnabled)
        assertTrue(submitted.isEmpty())
        input.setText("Reviewed transcript")
        assertTrue(confirm.isEnabled)
        confirm.performClick()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(listOf("Reviewed transcript"), submitted)
    }

    @Test fun cancellingAnEditedTranscriptDoesNotSubmitIt() {
        var submitted = false
        val dialog = showAudioTranscriptPreview(context, "Original") { submitted = true }
        checkNotNull(dialog.findViewById<EditText>(android.R.id.input)).setText("Edited")
        dialog.getButton(AlertDialog.BUTTON_NEGATIVE).performClick()
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse(submitted)
    }
}
