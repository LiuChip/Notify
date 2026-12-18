package com.example.qqaihelper.input

import android.content.DialogInterface
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import com.example.qqaihelper.HomeActivity
import com.example.qqaihelper.ai.ImageEndpoint
import com.example.qqaihelper.ui.showAudioUploadConsent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class UploadConsentDeviceTest {
    @Test fun declinedImageCannotBeReadByALateConfirmation() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            var reads = 0
            var requests = 0
            ImageInputController(
                recognizerFor = { requests++; error("Unexpected image request") },
                submitReviewedText = { error("Unexpected analysis") },
            ).use { controller ->
                controller.select(ImageEndpoint("https://image.example.test/v1/chat/completions", "fixture", "vision")) {
                    reads++
                    error("Unexpected image read")
                }
                val pending = controller.state.value as ImageInputState.AwaitingConsent
                assertTrue(pending.displayDestination.contains("image.example.test"))
                controller.cancel(pending.ticket)
                controller.allowUpload(pending.ticket)
                assertEquals(ImageInputState.Idle, controller.state.value)
                assertEquals(0, reads)
                assertEquals(0, requests)
            }
        }
    }

    @Test fun audioDialogShowsDestinationAndOnlyPositiveButtonStartsUpload() {
        ActivityScenario.launch(HomeActivity::class.java).use { scenario ->
            var requests = 0
            for (button in listOf(DialogInterface.BUTTON_NEGATIVE, DialogInterface.BUTTON_POSITIVE)) {
                scenario.onActivity { activity ->
                    val dialog = showAudioUploadConsent(activity, "audio.example.test") { requests++ }
                    val message = checkNotNull(dialog.findViewById<TextView>(android.R.id.message))
                    assertTrue(message.text.contains("audio.example.test"))
                    assertTrue(dialog.getButton(button).performClick())
                }
                InstrumentationRegistry.getInstrumentation().waitForIdleSync()
                assertEquals(if (button == DialogInterface.BUTTON_POSITIVE) 1 else 0, requests)
            }
        }
    }
}
