package com.example.qqaihelper.input

import android.net.Uri
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlin.coroutines.Continuation
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.resume
import kotlin.coroutines.suspendCoroutine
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
        val controller = AudioInputController(transcriber, { text -> PreparedAudioAnalysis { analyzed += text } }, Dispatchers.Unconfined)

        controller.requestTranscription(uri)?.join()

        assertEquals(AudioInputState.Preview(uri, "明天下午三点开会"), controller.state.value)
        assertTrue(analyzed.isEmpty())
    } }

    @Test fun editedPreviewIsAnalyzedOnlyAfterExplicitConfirmation() { runBlocking {
        val uri = uri("1")
        val analyzed = mutableListOf<String>()
        val controller = AudioInputController(RecordingTranscriber("原文"), { text -> PreparedAudioAnalysis { analyzed += text } }, Dispatchers.Unconfined)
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
        lateinit var finishStaleRequest: Continuation<String>
        val transcriber = object : AudioTranscriber {
            override suspend fun transcribe(uri: Uri): String =
                if (uri == firstUri) suspendCoroutine { finishStaleRequest = it } else "新结果"
        }
        val controller = AudioInputController(transcriber, { PreparedAudioAnalysis {} }, Dispatchers.Unconfined)
        val stale = checkNotNull(controller.requestTranscription(firstUri))
        controller.cancel()
        controller.requestTranscription(freshUri)?.join()
        finishStaleRequest.resume("过期结果")
        stale.join()
        assertEquals(AudioInputState.Preview(freshUri, "新结果"), controller.state.value)
    } }

    @Test fun timedOutTranscriptionDoesNotOfferAnalysis() { runBlocking {
        val uri = uri("slow")
        val controller = AudioInputController(object : AudioTranscriber {
            override suspend fun transcribe(uri: Uri): String {
                kotlinx.coroutines.delay(500)
                return "Late transcript"
            }
        }, { error("Timed out transcript must not be analyzed") }, Dispatchers.Unconfined,
            transcriptionTimeoutMillis = 25)
        controller.use {
            checkNotNull(it.requestTranscription(uri)).join()
            assertEquals(AudioInputState.Failed(uri, "Transcription timed out"), it.state.value)
            assertTrue(it.confirmPreview() == null)
        }
    } }

    @Test fun emptyTranscriptionDoesNotOfferAnalysis() { runBlocking {
        val uri = uri("1")
        val analyzed = mutableListOf<String>()
        val controller = AudioInputController(RecordingTranscriber("  "), { text -> PreparedAudioAnalysis { analyzed += text } }, Dispatchers.Unconfined)
        controller.requestTranscription(uri)?.join()
        assertEquals(AudioInputState.Failed(uri, "No speech was recognized"), controller.state.value)
        assertTrue(controller.confirmPreview() == null)
        assertTrue(analyzed.isEmpty())
    } }

    @Test fun onlyOneConfirmedAnalysisRunsAtOnce() { runBlocking {
        val analysis = CompletableDeferred<Unit>()
        var analysisCount = 0
        val controller = AudioInputController(RecordingTranscriber("提醒我开会"), {
            analysisCount++
            analysis.await()
            PreparedAudioAnalysis {}
        }, Dispatchers.Unconfined)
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
        val controller = AudioInputController(RecordingTranscriber("原文"), {
            analysisCount++
            analysis.await()
            PreparedAudioAnalysis {}
        }, Dispatchers.Unconfined)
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
        }, { PreparedAudioAnalysis {} }, Dispatchers.Unconfined)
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
            PreparedAudioAnalysis {}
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
        val controller = AudioInputController(RecordingTranscriber("原文"), { text ->
            analyzed = text
            analysis.await()
            PreparedAudioAnalysis {}
        }, Dispatchers.Unconfined)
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

    @Test fun cancellingReturnedJobsBeforeDispatchRestoresIdleOrPreview() { runBlocking {
        val uri = uri("queued")
        val dispatcher = QueuedDispatcher()
        val controller = AudioInputController(RecordingTranscriber("原文"), { PreparedAudioAnalysis {} }, dispatcher)
        val request = checkNotNull(controller.requestTranscription(uri))
        request.cancel()
        dispatcher.drain()
        request.join()
        assertEquals(AudioInputState.Idle, controller.state.value)

        controller.requestTranscription(uri)
        dispatcher.drain()
        val confirmation = checkNotNull(controller.confirmPreview())
        confirmation.cancel()
        dispatcher.drain()
        confirmation.join()
        assertEquals(AudioInputState.Preview(uri, "原文"), controller.state.value)
    } }

    @Test fun nonCooperativeTranscriberCannotPublishAfterReturnedJobCancellation() { runBlocking {
        val uri = uri("late")
        lateinit var resumeTranscription: Continuation<String>
        val controller = AudioInputController(object : AudioTranscriber {
            override suspend fun transcribe(uri: Uri): String = suspendCoroutine { resumeTranscription = it }
        }, { PreparedAudioAnalysis {} }, Dispatchers.Unconfined)

        val job = checkNotNull(controller.requestTranscription(uri))
        job.cancel()
        resumeTranscription.resume("迟到结果")
        job.join()

        assertEquals(AudioInputState.Idle, controller.state.value)
    } }

    @Test fun cancelledAnalysisCannotCommitAfterLatePreparation() { runBlocking {
        val uri = uri("late-analysis")
        lateinit var resumePreparation: Continuation<Unit>
        var commits = 0
        val controller = AudioInputController(RecordingTranscriber("原文"), {
            suspendCoroutine<Unit> { resumePreparation = it }
            PreparedAudioAnalysis { commits++ }
        }, Dispatchers.Unconfined)
        controller.requestTranscription(uri)?.join()
        val analysis = checkNotNull(controller.confirmPreview())

        controller.cancel()
        resumePreparation.resume(Unit)
        analysis.join()

        assertEquals(0, commits)
        assertEquals(AudioInputState.Preview(uri, "原文"), controller.state.value)
    } }

    @Test fun cancelledTranscriberCannotPublishLateFailure() { runBlocking {
        val uri = uri("late-failure")
        lateinit var resumeTranscription: Continuation<String>
        val controller = AudioInputController(object : AudioTranscriber {
            override suspend fun transcribe(uri: Uri): String = suspendCoroutine { resumeTranscription = it }
        }, { PreparedAudioAnalysis {} }, Dispatchers.Unconfined)

        val job = checkNotNull(controller.requestTranscription(uri))
        job.cancel()
        resumeTranscription.resumeWith(Result.failure(IllegalStateException("late failure")))
        job.join()

        assertEquals(AudioInputState.Idle, controller.state.value)
    } }

    @Test fun inlineCancellationOfAnalyzingSkipsPreparation() { runBlocking {
        val uri = uri("inline-analysis")
        var preparations = 0
        val controller = AudioInputController(RecordingTranscriber("原文"), {
            preparations++
            PreparedAudioAnalysis {}
        }, Dispatchers.Unconfined)
        controller.requestTranscription(uri)?.join()
        val observer = launch(Dispatchers.Unconfined) {
            controller.state.collect { if (it is AudioInputState.Analyzing) controller.cancel() }
        }
        try {
            val analysis = checkNotNull(controller.confirmPreview())
            analysis.join()
            assertEquals(0, preparations)
            assertTrue(analysis.isCancelled)
            assertEquals(AudioInputState.Preview(uri, "原文"), controller.state.value)
        } finally {
            observer.cancel()
        }
    } }

    @Test fun inlineReplacementKeepsOwnershipOfReplacementJob() { runBlocking {
        val oldUri = uri("old-inline")
        val newUri = uri("new-inline")
        val dispatcher = QueuedDispatcher()
        val transcriptions = mutableListOf<Uri>()
        val controller = AudioInputController(object : AudioTranscriber {
            override suspend fun transcribe(uri: Uri): String {
                transcriptions += uri
                return "原文"
            }
        }, { PreparedAudioAnalysis {} }, dispatcher)
        var replacement: Job? = null
        val observer = launch(Dispatchers.Unconfined) {
            controller.state.collect {
                if (it == AudioInputState.Transcribing(oldUri)) {
                    replacement = controller.requestTranscription(newUri)
                }
            }
        }
        try {
            val original = checkNotNull(controller.requestTranscription(oldUri))
            val current = checkNotNull(replacement)
            assertEquals(AudioInputState.Transcribing(newUri), controller.state.value)
            controller.cancel()
            dispatcher.drain()
            original.join()
            current.join()
            assertTrue(original.isCancelled)
            assertTrue(current.isCancelled)
            assertTrue(transcriptions.isEmpty())
            assertEquals(AudioInputState.Idle, controller.state.value)
        } finally {
            observer.cancel()
        }
    } }

    private class QueuedDispatcher : CoroutineDispatcher() {
        private val queue = ArrayDeque<Runnable>()
        override fun dispatch(context: CoroutineContext, block: Runnable) { queue.addLast(block) }
        fun drain() { while (queue.isNotEmpty()) queue.removeFirst().run() }
    }

    private class RecordingTranscriber(private val result: String) : AudioTranscriber {
        override suspend fun transcribe(uri: Uri) = result
    }

}
