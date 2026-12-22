package com.example.qqaihelper.ai

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

class ModelUsageCaptureTest {
    @Test
    fun localInferenceReportsOneAttemptWithUnknownTokenCounts() = runBlocking {
        val reports = mutableListOf<ModelUsageReport>()
        val capture = ModelUsageCapture("whisper-base", "audio_transcription", true) { reports += it }

        assertEquals("recognized speech", capture.track { "recognized speech" })
        assertEquals(
            listOf(ModelUsageReport("whisper-base", "audio_transcription", "local", true)),
            reports,
        )
    }

    @Test
    fun cancelledInferenceStillReportsOneAttempt() = runBlocking {
        val reports = mutableListOf<ModelUsageReport>()
        val capture = ModelUsageCapture("whisper-base", "audio_transcription", true) { reports += it }
        val request = async(start = CoroutineStart.UNDISPATCHED) { capture.track { awaitCancellation() } }

        request.cancelAndJoin()
        assertEquals(
            listOf(ModelUsageReport("whisper-base", "audio_transcription", "local", false)),
            reports,
        )
    }
}
