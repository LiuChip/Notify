package com.example.qqaihelper.input

import android.net.Uri
import java.io.ByteArrayInputStream
import java.io.IOException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ValidatingAudioTranscriberTest {
    private val uri = Uri.parse("content://audio/selected")

    @Test fun closesValidationStreamBeforeCallingProvider() { runBlocking {
        var closed = false
        val stream = object : ByteArrayInputStream("RIFF\u0024\u0000\u0000\u0000WAVE".toByteArray()) {
            override fun close() { closed = true }
        }
        val transcriber = ValidatingAudioTranscriber({ stream }, object : AudioTranscriber {
            override suspend fun transcribe(uri: Uri): String {
                assertTrue(closed)
                assertEquals(this@ValidatingAudioTranscriberTest.uri, uri)
                return "transcript"
            }
        })
        assertEquals("transcript", transcriber.transcribe(uri))
    } }

    @Test fun unreadableOrUnsupportedInputNeverReachesProvider() { runBlocking {
        for (source in listOf(null, "not audio".byteInputStream())) {
            val transcriber = ValidatingAudioTranscriber({ source }, object : AudioTranscriber {
                override suspend fun transcribe(uri: Uri): String = error("Provider was invoked")
            })
            val result = runCatching { transcriber.transcribe(uri) }
            assertTrue(result.exceptionOrNull() is IOException)
        }
    } }
}
