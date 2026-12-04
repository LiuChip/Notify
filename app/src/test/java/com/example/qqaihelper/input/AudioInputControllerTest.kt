package com.example.qqaihelper.input

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AudioInputControllerTest {
    @Test fun explicitRequestTranscribesIntoEditablePreviewWithoutAnalysis() = runBlocking {
        val transcriber = RecordingTranscriber("明天下午三点开会")
        val analyzed = mutableListOf<String>()
        val controller = AudioInputController(transcriber, { analyzed += it }, CoroutineScope(Dispatchers.Unconfined))

        controller.requestTranscription("content://audio/1").join()

        assertEquals(AudioInputState.Preview("content://audio/1", "明天下午三点开会"), controller.state.value)
        assertTrue(analyzed.isEmpty())
    }

    @Test fun editedPreviewIsAnalyzedOnlyAfterExplicitConfirmation() = runBlocking {
        val analyzed = mutableListOf<String>()
        val controller = AudioInputController(RecordingTranscriber("原文"), { analyzed += it }, CoroutineScope(Dispatchers.Unconfined))
        controller.requestTranscription("content://audio/1").join()
        controller.editPreview("已修订")
        assertTrue(analyzed.isEmpty())

        controller.confirmPreview()?.join()

        assertEquals(listOf("已修订"), analyzed)
        assertEquals(AudioInputState.Idle, controller.state.value)
    }

    @Test fun cancelAndReplacementIsolateStaleTranscriptionResult() = runBlocking {
        val first = CompletableDeferred<String>()
        val transcriber = QueueTranscriber(listOf(first, CompletableDeferred("新结果")))
        val controller = AudioInputController(transcriber, {}, CoroutineScope(Dispatchers.Unconfined))
        val stale = controller.requestTranscription("content://audio/old")
        yield()
        controller.cancel()
        val fresh = controller.requestTranscription("content://audio/new")
        yield()
        first.complete("过期结果")

        stale.join()
        fresh.join()

        assertEquals(AudioInputState.Preview("content://audio/new", "新结果"), controller.state.value)
    }

    @Test fun emptyTranscriptionDoesNotOfferAnalysis() = runBlocking {
        val analyzed = mutableListOf<String>()
        val controller = AudioInputController(RecordingTranscriber("  "), { analyzed += it }, CoroutineScope(Dispatchers.Unconfined))

        controller.requestTranscription("content://audio/1").join()

        assertEquals(AudioInputState.Failed("content://audio/1", "No speech was recognized"), controller.state.value)
        assertTrue(controller.confirmPreview() == null)
        assertFalse(analyzed.isNotEmpty())
    }

    @Test fun onlyOneConfirmedAnalysisRunsAtOnce() { runBlocking {
        val analysis = CompletableDeferred<Unit>()
        var analysisCount = 0
        val controller = AudioInputController(
            RecordingTranscriber("提醒我开会"),
            { analysisCount++; analysis.await() },
            CoroutineScope(Dispatchers.Unconfined)
        )
        controller.requestTranscription("content://audio/1").join()

        val firstConfirmation = controller.confirmPreview()
        val duplicateConfirmation = controller.confirmPreview()
        assertTrue(firstConfirmation != null)
        assertTrue(duplicateConfirmation == null)
        assertEquals(1, analysisCount)

        analysis.complete(Unit)
        firstConfirmation?.join()
    } }

    private class RecordingTranscriber(private val result: String) : AudioTranscriber {
        override suspend fun transcribe(uri: String) = result
    }

    private class QueueTranscriber(private val results: List<CompletableDeferred<String>>) : AudioTranscriber {
        private var index = 0
        override suspend fun transcribe(uri: String): String = results[index++].await()
    }
}
