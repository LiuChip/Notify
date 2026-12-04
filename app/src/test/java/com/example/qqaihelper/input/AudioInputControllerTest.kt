package com.example.qqaihelper.input

import android.net.Uri
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class AudioInputControllerTest {
    private fun uri(path: String): Uri = Uri.parse("content://audio/$path")

    @Test fun explicitRequestTranscribesIntoEditablePreviewWithoutAnalysis() { runBlocking {
        val uri = uri("1")
        val transcriber = RecordingTranscriber("明天下午三点开会")
        val analyzed = mutableListOf<String>()
        val controller = AudioInputController(transcriber, { analyzed += it }, Dispatchers.Unconfined)

        controller.requestTranscription(uri)?.join()

        assertEquals(AudioInputState.Preview(uri, "明天下午三点开会"), controller.state.value)
        assertTrue(analyzed.isEmpty())
    } }

    @Test fun editedPreviewIsAnalyzedOnlyAfterExplicitConfirmation() { runBlocking {
        val uri = uri("1")
        val analyzed = mutableListOf<String>()
        val controller = AudioInputController(RecordingTranscriber("原文"), { analyzed += it }, Dispatchers.Unconfined)
        controller.requestTranscription(uri)?.join()
        controller.editPreview("已修订")
        assertTrue(analyzed.isEmpty())

        controller.confirmPreview()?.join()

        assertEquals(listOf("已修订"), analyzed)
        assertEquals(AudioInputState.Idle, controller.state.value)
    } }

    @Test fun cancelAndReplacementIsolateStaleTranscriptionResult() { runBlocking {
        val firstUri = uri("old")
        val freshUri = uri("new")
        val first = CompletableDeferred<String>()
        val transcriber = QueueTranscriber(listOf(first, CompletableDeferred("新结果")))
        val controller = AudioInputController(transcriber, {}, Dispatchers.Unconfined)
        val stale = controller.requestTranscription(firstUri)
        yield()
        controller.cancel()
        val fresh = controller.requestTranscription(freshUri)
        yield()
        first.complete("过期结果")

        stale?.join()
        fresh?.join()
        assertEquals(AudioInputState.Preview(freshUri, "新结果"), controller.state.value)
    } }

    @Test fun emptyTranscriptionDoesNotOfferAnalysis() { runBlocking {
        val uri = uri("1")
        val analyzed = mutableListOf<String>()
        val controller = AudioInputController(RecordingTranscriber("  "), { analyzed += it }, Dispatchers.Unconfined)
        controller.requestTranscription(uri)?.join()
        assertEquals(AudioInputState.Failed(uri, "No speech was recognized"), controller.state.value)
        assertTrue(controller.confirmPreview() == null)
        assertTrue(analyzed.isEmpty())
    } }

    @Test fun onlyOneConfirmedAnalysisRunsAtOnce() { runBlocking {
        val analysis = CompletableDeferred<Unit>()
        var analysisCount = 0
        val controller = AudioInputController(RecordingTranscriber("提醒我开会"), { analysisCount++; analysis.await() }, Dispatchers.Unconfined)
        controller.requestTranscription(uri("1"))?.join()
        val firstConfirmation = controller.confirmPreview()
        assertTrue(firstConfirmation != null)
        assertTrue(controller.confirmPreview() == null)
        assertEquals(1, analysisCount)
        analysis.complete(Unit)
        firstConfirmation?.join()
    } }

    @Test fun cancelAnalysisPreservesPreviewAndAllowsRetry() { runBlocking {
        val uri = uri("1")
        val analysis = CompletableDeferred<Unit>()
        var analysisCount = 0
        val controller = AudioInputController(RecordingTranscriber("原文"), { analysisCount++; analysis.await() }, Dispatchers.Unconfined)
        controller.requestTranscription(uri)?.join()
        val preview = AudioInputState.Preview(uri, "原文")
        val inFlight = controller.confirmPreview()
        controller.cancel()
        inFlight?.join()
        assertEquals(preview, controller.state.value)
        analysis.complete(Unit)
        val retry = controller.confirmPreview()
        assertTrue(retry != null)
        assertEquals(2, analysisCount)
        retry?.join()
        assertEquals(AudioInputState.Idle, controller.state.value)
    } }

    @Test fun closeRejectsNewRequestsAndCancelsItsOwnedWorkOnly() { runBlocking {
        val uri = uri("1")
        val started = CompletableDeferred<Unit>()
        val transcription = CompletableDeferred<String>()
        val controller = AudioInputController(object : AudioTranscriber {
            override suspend fun transcribe(uri: Uri): String { started.complete(Unit); return transcription.await() }
        }, {}, Dispatchers.Unconfined)
        val request = controller.requestTranscription(uri)
        started.await()
        controller.close()
        request?.join()
        assertEquals(AudioInputState.Idle, controller.state.value)
        assertTrue(controller.requestTranscription(uri) == null)
        assertTrue(request?.isCancelled == true)
    } }

    @Test fun staleAnalysisFinallyDoesNotUnlockReplacementAnalysis() { runBlocking {
        val uri = uri("1")
        val firstAnalysis = CompletableDeferred<Unit>()
        val secondAnalysis = CompletableDeferred<Unit>()
        var calls = 0
        val controller = AudioInputController(RecordingTranscriber("原文"), {
            calls++
            if (calls == 1) firstAnalysis.await() else secondAnalysis.await()
        }, Dispatchers.Unconfined)
        controller.requestTranscription(uri)?.join()
        val first = controller.confirmPreview()
        controller.cancel()
        val second = controller.confirmPreview()
        assertTrue(second != null)
        firstAnalysis.complete(Unit)
        first?.join()
        assertTrue(controller.confirmPreview() == null)
        assertEquals(2, calls)
        secondAnalysis.complete(Unit)
        second?.join()
    } }

    @Test fun editsAreIgnoredWhileAnalysisUsesConfirmedSnapshot() { runBlocking {
        val uri = uri("1")
        val analysis = CompletableDeferred<Unit>()
        var analyzed: String? = null
        val controller = AudioInputController(RecordingTranscriber("原文"), { analyzed = it; analysis.await() }, Dispatchers.Unconfined)
        controller.requestTranscription(uri)?.join()
        val preview = AudioInputState.Preview(uri, "原文")
        val confirmation = controller.confirmPreview()
        controller.editPreview("不应替换确认快照")
        assertEquals(AudioInputState.Analyzing(uri, "原文"), controller.state.value)
        assertEquals("原文", analyzed)
        analysis.complete(Unit)
        confirmation?.join()
        assertEquals(AudioInputState.Idle, controller.state.value)
    } }

    private class RecordingTranscriber(private val result: String) : AudioTranscriber {
        override suspend fun transcribe(uri: Uri) = result
    }

    private class QueueTranscriber(private val results: List<CompletableDeferred<String>>) : AudioTranscriber {
        private var index = 0
        override suspend fun transcribe(uri: Uri): String = results[index++].await()
    }
}
