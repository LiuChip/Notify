package com.example.qqaihelper.ui

import android.content.Context
import android.net.Uri
import android.os.Looper
import android.view.ContextThemeWrapper
import android.widget.CheckBox
import android.widget.EditText
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.test.core.app.ApplicationProvider
import com.example.qqaihelper.ai.ImageEndpoint
import com.example.qqaihelper.ai.ImagePayload
import com.example.qqaihelper.ai.ImageRecognizer
import java.io.ByteArrayInputStream
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@LooperMode(LooperMode.Mode.PAUSED)
class GalleryImageInputTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun consentBindsSnapshotAndDestinationThenSeparateReviewAdmitsEditedText() = exercise { fixture ->
        fixture.select()
        val consent = checkNotNull(fixture.input.dialog)
        assertTrue(consent.findViewById<TextView>(android.R.id.message)!!.text.contains(fixture.endpoint.displayDestination))
        assertEquals(1, fixture.opens)
        assertEquals(0, fixture.decoded)
        assertEquals(0, fixture.recognized)
        fixture.providerBytes.fill(9)
        fixture.click(consent, AlertDialog.BUTTON_POSITIVE)
        val review = checkNotNull(fixture.input.dialog)
        assertNotSame(consent, review)
        assertEquals(1, fixture.opens)
        assertEquals(1, fixture.decoded)
        assertEquals(1, fixture.recognized)
        assertTrue(fixture.admitted.isEmpty())
        val edit = checkNotNull(review.findViewById<EditText>(android.R.id.edit))
        assertEquals("recognized", edit.text.toString())
        edit.setText("  ")
        fixture.click(review, AlertDialog.BUTTON_POSITIVE)
        assertSame(review, fixture.input.dialog)
        edit.setText("edited text")
        fixture.busy = true
        fixture.click(review, AlertDialog.BUTTON_POSITIVE)
        assertSame(review, fixture.input.dialog)
        assertEquals("edited text", edit.text.toString())
        assertTrue(fixture.admitted.isEmpty())
        fixture.busy = false
        fixture.click(review, AlertDialog.BUTTON_POSITIVE)
        assertNull(fixture.input.dialog)
        assertEquals(listOf("edited text"), fixture.admitted)
        assertTrue(folder.root.listFiles()!!.isEmpty())
    }

    @Test fun closingWithConsentVisibleDiscardsSnapshotAndRejectsLateClick() = exercise { fixture ->
        fixture.select()
        val consent = checkNotNull(fixture.input.dialog)
        assertTrue(folder.root.listFiles()!!.isNotEmpty())
        fixture.input.close()
        fixture.click(consent, AlertDialog.BUTTON_POSITIVE)
        assertFalse(consent.isShowing)
        assertNull(fixture.input.dialog)
        assertEquals(0, fixture.decoded)
        assertEquals(0, fixture.recognized)
        assertTrue(fixture.admitted.isEmpty())
        assertTrue(folder.root.listFiles()!!.isEmpty())
    }

    @Test fun reviewCanOptIntoEditedRowsWhileNormalSubmissionStaysSingle() = exercise { fixture ->
        fixture.select()
        fixture.click(checkNotNull(fixture.input.dialog), AlertDialog.BUTTON_POSITIVE)
        val review = checkNotNull(fixture.input.dialog)
        val edit = checkNotNull(review.findViewById<EditText>(android.R.id.edit))
        edit.setText("first\nsecond")
        val checkbox = checkNotNull(review.findViewById<CheckBox>(android.R.id.checkbox))
        assertFalse(checkbox.isChecked)
        fixture.click(review, AlertDialog.BUTTON_POSITIVE)
        assertEquals(listOf("first\nsecond"), fixture.admitted)
        assertTrue(fixture.batches.isEmpty())

        fixture.select()
        fixture.click(checkNotNull(fixture.input.dialog), AlertDialog.BUTTON_POSITIVE)
        val batchReview = checkNotNull(fixture.input.dialog)
        val rows = checkNotNull(batchReview.findViewById<EditText>(android.R.id.edit))
        val byLine = checkNotNull(batchReview.findViewById<CheckBox>(android.R.id.checkbox))
        rows.setText("exam\n".repeat(21))
        assertFalse(byLine.isEnabled)
        rows.setText(" exam A\n\n exam B ")
        assertTrue(byLine.isEnabled)
        byLine.performClick()
        rows.setText(" corrected A\n\n exam B ")
        assertTrue(fixture.batches.isEmpty())
        fixture.click(batchReview, AlertDialog.BUTTON_POSITIVE)
        fixture.click(batchReview, AlertDialog.BUTTON_POSITIVE)
        assertEquals(listOf(listOf("corrected A", "exam B")), fixture.batches)
    }

    private fun exercise(block: (Fixture) -> Unit) {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        try {
            Fixture(scope).let { fixture -> fixture.input.use { block(fixture) } }
        } finally {
            scope.cancel()
        }
    }

    private inner class Fixture(scope: CoroutineScope) {
        val endpoint = ImageEndpoint("https://gallery.example.test:8443/v1", "private-key", "vision")
        var opens = 0
        var decoded = 0
        var recognized = 0
        var busy = false
        val providerBytes = byteArrayOf(1, 2, 3)
        val admitted = mutableListOf<String>()
        val batches = mutableListOf<List<String>>()
        val input = GalleryImageInput(
            context = ContextThemeWrapper(ApplicationProvider.getApplicationContext<Context>(), com.example.qqaihelper.R.style.Theme_QQAIHelper),
            scope = scope,
            privateDirectory = folder.root,
            resolveEndpoint = { endpoint },
            openSource = { opens++; ByteArrayInputStream(providerBytes) },
            preparePayload = { stream ->
                decoded++
                assertArrayEquals(byteArrayOf(1, 2, 3), stream.readBytes())
                ImagePayload("image/png", byteArrayOf(4))
            },
            recognizerFor = { bound ->
                assertSame(endpoint, bound)
                ImageRecognizer { payload ->
                    recognized++
                    assertArrayEquals(byteArrayOf(4), payload.bytes)
                    "recognized"
                }
            },
            submitRows = { batches.add(it) },
            submitText = { if (busy) false else { admitted += it; true } },
            showFailure = { error("unexpected failure resource: $it") },
            openSettings = { error("unexpected settings request") },
            io = Dispatchers.Main.immediate,
        )

        fun select() {
            input.select(Uri.parse("content://fixture/selected"))
            shadowOf(Looper.getMainLooper()).idle()
        }

        fun click(dialog: AlertDialog, button: Int) {
            dialog.getButton(button).performClick()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }
}
