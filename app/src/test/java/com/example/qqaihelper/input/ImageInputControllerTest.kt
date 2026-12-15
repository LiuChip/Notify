package com.example.qqaihelper.input

import com.example.qqaihelper.ai.ImageEndpoint
import com.example.qqaihelper.ai.ImagePayload
import com.example.qqaihelper.ai.ImageRecognizer
import com.example.qqaihelper.ai.ImageRecognitionException
import kotlinx.coroutines.CoroutineDispatcher
import kotlin.coroutines.Continuation
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.resume
import kotlin.coroutines.suspendCoroutine
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

// Private draft. Promote the first test alone when the implementation gates clear.
class ImageInputControllerTest {
    @Test fun oneConsentRecognizesOnlyThatImageAndOnlySeparateEditedReviewStartsAnalysis() {
        val dispatcher = QueuedDispatcher()
        val advertised = ImageEndpoint("https://first.example.test/v1/chat/completions", "test-key", "vision-a")
        var configured = advertised
        val fixture = ImagePayload("image/png", byteArrayOf(1, 2, 3)) // opaque controller fixture
        val endpointCalls = mutableListOf<ImageEndpoint>()
        val payloadCalls = mutableListOf<ImagePayload>()
        val analysisCalls = mutableListOf<String>()
        var preparations = 0
        ImageInputController(
            recognizerFor = { endpoint ->
                endpointCalls += endpoint
                ImageRecognizer { payload -> payloadCalls += payload; "recognized source" }
            },
            submitReviewedText = { analysisCalls += it; true },
            dispatcher = dispatcher,
        ).use { controller ->
            controller.select(configured) { preparations++; fixture }
            val consent = controller.state.value as ImageInputState.AwaitingConsent
            assertEquals("https://first.example.test:443", consent.displayDestination)
            dispatcher.drain()
            assertEquals(0, preparations)
            assertTrue(endpointCalls.isEmpty())
            assertTrue(payloadCalls.isEmpty())
            controller.confirmPreview(consent.ticket, "there is no preview yet")
            assertTrue(analysisCalls.isEmpty())

            // A settings change cannot silently change the already displayed destination.
            configured = ImageEndpoint("https://other.example.test/v1/chat/completions", "other-key", "vision-b")
            controller.allowUpload(consent.ticket)
            controller.allowUpload(consent.ticket)
            dispatcher.drain()

            assertEquals(1, preparations)
            assertSame(advertised, endpointCalls.single())
            assertNotSame(configured, endpointCalls.single())
            assertEquals(fixture.mimeType, payloadCalls.single().mimeType)
            assertArrayEquals(fixture.bytes, payloadCalls.single().bytes)
            val preview = controller.state.value as ImageInputState.Preview
            assertSame(consent.ticket, preview.ticket)
            assertEquals("recognized source", preview.text)
            assertTrue(analysisCalls.isEmpty())

            controller.confirmPreview(preview.ticket, " \n\t")
            dispatcher.drain()
            assertEquals(preview, controller.state.value)
            assertTrue(analysisCalls.isEmpty())
            controller.confirmPreview(preview.ticket, "user-edited text")
            controller.confirmPreview(preview.ticket, "a duplicate must not win")
            controller.allowUpload(consent.ticket)
            dispatcher.drain()
            assertEquals(listOf("user-edited text"), analysisCalls)
            assertEquals(1, payloadCalls.size)
        }
        dispatcher.drain()
    }

    // Next RED, after the tracer has passed. The old fake deliberately ignores cancellation.
    @Test fun replacedConsentAndLateRecognitionCannotActOnTheNewSelection() {
        val dispatcher = QueuedDispatcher()
        val endpoint = ImageEndpoint("https://first.example.test/v1/chat/completions", "test-key", "vision-a")
        val calls = mutableListOf<Int>()
        val analysisCalls = mutableListOf<String>()
        lateinit var finishOld: Continuation<String>
        ImageInputController(
            recognizerFor = {
                ImageRecognizer { image ->
                    val number = image.bytes.single().toInt()
                    calls += number
                    if (number == 1) suspendCoroutine { finishOld = it } else "fresh result"
                }
            },
            submitReviewedText = { analysisCalls += it; true },
            dispatcher = dispatcher,
        ).use { controller ->
            controller.select(endpoint) { error("superseded consent must not prepare an image") }
            val staleConsent = (controller.state.value as ImageInputState.AwaitingConsent).ticket
            controller.select(endpoint) { ImagePayload("image/png", byteArrayOf(1)) }
            val old = (controller.state.value as ImageInputState.AwaitingConsent).ticket
            controller.allowUpload(staleConsent)
            dispatcher.drain()
            assertTrue(calls.isEmpty())
            assertSame(old, (controller.state.value as ImageInputState.AwaitingConsent).ticket)

            controller.allowUpload(old)
            dispatcher.drain()
            assertEquals(listOf(1), calls)
            controller.select(endpoint) { ImagePayload("image/png", byteArrayOf(2)) }
            val fresh = (controller.state.value as ImageInputState.AwaitingConsent).ticket
            controller.allowUpload(fresh)
            dispatcher.drain()
            assertEquals(listOf(1, 2), calls)
            val preview = controller.state.value as ImageInputState.Preview
            assertSame(fresh, preview.ticket)
            assertEquals("fresh result", preview.text)

            finishOld.resume("late stale result")
            dispatcher.drain()
            assertEquals(preview, controller.state.value)
            controller.cancel(old)
            controller.confirmPreview(old, "stale reviewed text")
            dispatcher.drain()
            assertTrue(analysisCalls.isEmpty())
            assertEquals(preview, controller.state.value)
            controller.confirmPreview(fresh, "fresh reviewed text")
            dispatcher.drain()
            assertEquals(listOf("fresh reviewed text"), analysisCalls)
        }
        dispatcher.drain()
    }

    @Test fun cancelDuringPreparationDiscardsLatePayloadAndCannotReuseConsent() {
        val dispatcher = QueuedDispatcher()
        val endpoint = ImageEndpoint("https://first.example.test/v1/chat/completions", "test-key", "vision-a")
        var recognitionCalls = 0
        val analysisCalls = mutableListOf<String>()
        lateinit var finishPreparation: Continuation<ImagePayload>
        ImageInputController(
            recognizerFor = { ImageRecognizer { recognitionCalls++; "not a preview" } },
            submitReviewedText = { analysisCalls += it; true },
            dispatcher = dispatcher,
        ).use { controller ->
            controller.select(endpoint) { suspendCoroutine { finishPreparation = it } }
            val ticket = (controller.state.value as ImageInputState.AwaitingConsent).ticket
            controller.allowUpload(ticket)
            dispatcher.drain()
            controller.cancel(ticket)
            assertEquals(ImageInputState.Idle, controller.state.value)

            finishPreparation.resume(ImagePayload("image/png", byteArrayOf(1)))
            controller.allowUpload(ticket)
            controller.confirmPreview(ticket, "stale text")
            dispatcher.drain()
            assertEquals(ImageInputState.Idle, controller.state.value)
            assertEquals(0, recognitionCalls)
            assertTrue(analysisCalls.isEmpty())
        }
        dispatcher.drain()
    }

    @Test fun closingBeforeDispatchPreventsPreparationAndRejectsFutureSelections() {
        val dispatcher = QueuedDispatcher()
        val endpoint = ImageEndpoint("https://first.example.test/v1/chat/completions", "test-key", "vision-a")
        var preparations = 0
        ImageInputController(
            recognizerFor = { error("closed controller must never create a recognizer") },
            submitReviewedText = { error("closed controller must never analyze text") },
            dispatcher = dispatcher,
        ).use { controller ->
            controller.select(endpoint) { preparations++; ImagePayload("image/png", byteArrayOf(1)) }
            val ticket = (controller.state.value as ImageInputState.AwaitingConsent).ticket
            controller.allowUpload(ticket)
            controller.close()
            controller.select(endpoint) { preparations++; ImagePayload("image/png", byteArrayOf(2)) }
            controller.allowUpload(ticket)
            dispatcher.drain()
            assertEquals(0, preparations)
            assertEquals(ImageInputState.Idle, controller.state.value)
        }
        dispatcher.drain()
    }

    @Test fun safeFailuresDistinguishVisionCapabilityFromAuthenticationAndLimits() {
        val endpoint = ImageEndpoint("https://example.test/v1", "private", "model")
        val dispatcher = QueuedDispatcher()
        val reason = ImageRecognitionException.Reason.HTTP_ERROR
        for ((status, expected) in listOf(
            401 to ImageInputFailure.AUTH, 404 to ImageInputFailure.ENDPOINT,
            422 to ImageInputFailure.UNSUPPORTED, 429 to ImageInputFailure.BUSY,
        )) {
            ImageInputController(
                recognizerFor = { ImageRecognizer { throw ImageRecognitionException(reason, status) } },
                submitReviewedText = { error("failed recognition cannot enter analysis") },
                dispatcher = dispatcher,
            ).use { controller ->
                controller.select(endpoint) { ImagePayload("image/png", byteArrayOf(1)) }
                controller.allowUpload(checkNotNull(controller.state.value.ticket))
                dispatcher.drain()
                assertEquals(expected, (controller.state.value as ImageInputState.Failed).reason)
            }
        }
    }

    @Test fun recognitionFailureExposesOnlySafeReasonAndDoesNotAdvanceToAnalysis() {
        val dispatcher = QueuedDispatcher()
        val endpoint = ImageEndpoint("https://first.example.test/v1/chat/completions", "test-key", "vision-a")
        var recognitionCalls = 0
        val analysisCalls = mutableListOf<String>()
        ImageInputController(
            recognizerFor = {
                ImageRecognizer {
                    recognitionCalls++
                    error("private provider response that must not be published")
                }
            },
            submitReviewedText = { analysisCalls += it; true },
            dispatcher = dispatcher,
        ).use { controller ->
            controller.select(endpoint) { ImagePayload("image/png", byteArrayOf(1)) }
            val ticket = (controller.state.value as ImageInputState.AwaitingConsent).ticket
            controller.allowUpload(ticket)
            dispatcher.drain()
            assertEquals(ImageInputState.Failed(ticket, ImageInputFailure.RECOGNITION_FAILED), controller.state.value)
            controller.allowUpload(ticket)
            controller.confirmPreview(ticket, "failure is not a preview")
            dispatcher.drain()
            assertEquals(1, recognitionCalls)
            assertTrue(analysisCalls.isEmpty())
        }
        dispatcher.drain()
    }

    @Test fun busyRejectionKeepsTheSamePreviewAndBlocksReentrantConfirmationUntilRetry() {
        val dispatcher = QueuedDispatcher()
        var busy = true
        val attempts = mutableListOf<String>()
        lateinit var controller: ImageInputController
        lateinit var preview: ImageInputState.Preview
        controller = ImageInputController(
            recognizerFor = { ImageRecognizer { "original" } },
            submitReviewedText = { text ->
                attempts += text
                assertEquals(false, controller.confirmPreview(preview.ticket, "reentrant"))
                !busy
            },
            dispatcher = dispatcher,
        )
        controller.use {
            preview = readyPreview(controller, dispatcher)
            assertEquals(false, controller.confirmPreview(preview.ticket, "edited"))
            assertSame(preview, controller.state.value)
            busy = false
            assertEquals(true, controller.confirmPreview(preview.ticket, "edited"))
            assertEquals(ImageInputState.Idle, controller.state.value)
            assertEquals(false, controller.confirmPreview(preview.ticket, "edited"))
            assertEquals(listOf("edited", "edited"), attempts)
        }
    }

    @Test fun rejectingCallbackCannotRestorePreviewOverReentrantReplacement() {
        val dispatcher = QueuedDispatcher()
        lateinit var controller: ImageInputController
        controller = ImageInputController(
            recognizerFor = { ImageRecognizer { "original" } },
            submitReviewedText = {
                controller.select(ImageEndpoint("https://replacement.example.test/v1", "key", "vision")) {
                    error("no consent for replacement")
                }
                false
            },
            dispatcher = dispatcher,
        )
        controller.use {
            val preview = readyPreview(controller, dispatcher)
            assertEquals(false, controller.confirmPreview(preview.ticket, "edited"))
            val replacement = controller.state.value as ImageInputState.AwaitingConsent
            assertNotSame(preview.ticket, replacement.ticket)
            assertEquals("https://replacement.example.test:443", replacement.displayDestination)
        }
    }

    @Test fun throwingCallbackPropagatesAndDoesNotAllowAmbiguousAdmissionToBeRetried() {
        val dispatcher = QueuedDispatcher()
        val failure = IllegalStateException("admission outcome unknown")
        var attempts = 0
        ImageInputController(
            recognizerFor = { ImageRecognizer { "original" } },
            submitReviewedText = { attempts++; throw failure },
            dispatcher = dispatcher,
        ).use { controller ->
            val preview = readyPreview(controller, dispatcher)
            assertSame(failure, org.junit.Assert.assertThrows(IllegalStateException::class.java) {
                controller.confirmPreview(preview.ticket, "edited")
            })
            assertEquals(ImageInputState.Idle, controller.state.value)
            assertEquals(false, controller.confirmPreview(preview.ticket, "edited"))
            assertEquals(1, attempts)
        }
    }

    private fun readyPreview(controller: ImageInputController, dispatcher: QueuedDispatcher): ImageInputState.Preview {
        val endpoint = ImageEndpoint("https://first.example.test/v1", "key", "vision")
        controller.select(endpoint) { ImagePayload("image/png", byteArrayOf(1)) }
        controller.allowUpload((controller.state.value as ImageInputState.AwaitingConsent).ticket)
        dispatcher.drain()
        return controller.state.value as ImageInputState.Preview
    }

    // One test thread, no real time, Android, coroutines-test, or network.
    private class QueuedDispatcher : CoroutineDispatcher() {
        private val queue = ArrayDeque<Runnable>()
        override fun dispatch(context: CoroutineContext, block: Runnable) { queue.addLast(block) }
        fun drain() { while (queue.isNotEmpty()) queue.removeFirst().run() }
    }
}
