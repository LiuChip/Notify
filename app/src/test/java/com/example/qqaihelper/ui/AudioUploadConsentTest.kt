package com.example.qqaihelper.ui

import android.content.Context
import android.os.Looper
import android.view.ContextThemeWrapper
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AudioUploadConsentTest {
    private val context = ContextThemeWrapper(ApplicationProvider.getApplicationContext<Context>(),
        com.google.android.material.R.style.Theme_Material3_DayNight_NoActionBar)

    @Test fun cancelDoesNotAuthorizeUpload() {
        var uploads = 0
        val dialog = showAudioUploadConsent(context, "speech.example") { uploads++ }
        assertEquals(0, uploads)
        dialog.getButton(AlertDialog.BUTTON_NEGATIVE).performClick()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(0, uploads)
    }

    @Test fun explicitlyConfirmsUploadToShownHost() {
        var uploads = 0
        val dialog = showAudioUploadConsent(context, "speech.example") { uploads++ }
        assertTrue(dialog.findViewById<TextView>(android.R.id.message)!!.text.contains("speech.example"))
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(1, uploads)
    }
}
