package com.example.qqaihelper.tools

import android.net.Uri
import java.io.IOException
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class OcrPreviewLoaderTest {
    private val image = Uri.parse("content://test.images/calendar")

    @Test
    fun rejectsRemoteInputWithoutCallingEngine() = runBlocking {
        val loader = OcrPreviewLoader({ fail("Engine must not see the remote URI"); "" })
        assertFailure(OcrPreviewLoader.Failure.INVALID_URI) {
            loader.load(Uri.parse("https://example.com/calendar.jpg"))
        }
    }

    @Test
    fun preservesTextOrderForReview() = runBlocking {
        val recognized = "\u5468\u4e00 09:00\n\u5468\u4e8c 10:00"
        val loader = OcrPreviewLoader({ uri -> assertEquals(image, uri); recognized })
        loader.load(image).use { preview ->
            assertEquals(recognized, preview.text)
            assertNull(preview.confirm(" "))
        }
    }

    @Test
    fun classifiesBlankRecognitionAndEngineFailure() = runBlocking {
        assertFailure(OcrPreviewLoader.Failure.NO_TEXT) { OcrPreviewLoader({ "\n " }).load(image) }
        assertFailure(OcrPreviewLoader.Failure.RECOGNITION_FAILED) {
            OcrPreviewLoader({ throw IOException("private path") }).load(image)
        }
    }

    @Test
    fun timesOutWaitingForRecognition() = runBlocking {
        assertFailure(OcrPreviewLoader.Failure.TIMED_OUT) {
            OcrPreviewLoader({ awaitCancellation() }, timeoutMillis = 30).load(image)
        }
    }

    private suspend fun assertFailure(expected: OcrPreviewLoader.Failure, block: suspend () -> Unit) {
        try {
            block()
            fail("Expected $expected")
        } catch (error: OcrPreviewLoader.LoadException) {
            assertEquals(expected, error.reason)
            assertEquals(expected.name, error.message)
        }
    }
}
