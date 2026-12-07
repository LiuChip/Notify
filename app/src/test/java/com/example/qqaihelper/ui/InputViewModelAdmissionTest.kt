package com.example.qqaihelper.ui

import android.content.Context
import android.os.Looper
import androidx.lifecycle.Observer
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import com.example.qqaihelper.ai.AnalysisCoordinator
import com.example.qqaihelper.ai.ImageEndpoint
import com.example.qqaihelper.ai.ImagePayload
import com.example.qqaihelper.ai.ImageRecognizer
import com.example.qqaihelper.ai.LlmClient
import com.example.qqaihelper.data.AppGraph
import com.example.qqaihelper.data.ScheduleDbHelper
import com.example.qqaihelper.input.ImageInputController
import com.example.qqaihelper.input.ImageInputState
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@LooperMode(LooperMode.Mode.PAUSED)
class InputViewModelAdmissionTest {
    @Test fun textAdmissionIsSynchronousAndBusyRejectionKeepsTheImagePreview() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val graph = AppGraph(context)
        val analysisStarted = CountDownLatch(1)
        val client = object : LlmClient {
            override suspend fun complete(system: String, user: String, timeoutMs: Long): String {
                analysisStarted.countDown()
                awaitCancellation()
            }
        }
        val viewModel = InputViewModel(
            AnalysisCoordinator(graph.items, graph.profiles, client, graph.clock),
            graph.decisionApplier,
        ) { error("gated analysis must not reach the applier") }
        val stateChanges = mutableListOf<AnalysisState>()
        val reentrantAttempts = mutableListOf<Boolean>()
        val observer = Observer<AnalysisState> { state ->
            stateChanges += state
            if (state === AnalysisState.Loading) {
                reentrantAttempts += viewModel.tryAnalyzeText("reentrant submission")
            }
        }
        viewModel.state.observeForever(observer)
        try {
            ImageInputController(
                recognizerFor = { ImageRecognizer { "recognized" } },
                submitReviewedText = viewModel::tryAnalyzeText,
                dispatcher = Dispatchers.Main.immediate,
            ).use { controller ->
                controller.select(ImageEndpoint("https://example.test/v1", "key", "vision")) {
                    ImagePayload("image/png", byteArrayOf(1))
                }
                controller.allowUpload(checkNotNull(controller.state.value.ticket))
                shadowOf(Looper.getMainLooper()).idle()
                val preview = controller.state.value as ImageInputState.Preview

                assertFalse(viewModel.tryAnalyzeText(" \t\n"))
                assertFalse(controller.confirmPreview(preview.ticket, " \n"))
                assertSame(AnalysisState.Idle, viewModel.state.value)
                assertSame(preview, controller.state.value)

                assertTrue(viewModel.tryAnalyzeText("unrelated text"))
                assertSame(AnalysisState.Loading, viewModel.state.value)
                assertEquals(listOf(false), reentrantAttempts)
                assertFalse(viewModel.tryAnalyzeText("busy text"))
                assertFalse(controller.confirmPreview(preview.ticket, "edited text"))
                assertSame(preview, controller.state.value)
                assertEquals(listOf(AnalysisState.Idle, AnalysisState.Loading), stateChanges)
                assertTrue("admitted analysis must reach fake model", analysisStarted.await(5, TimeUnit.SECONDS))
            }
        } finally {
            viewModel.state.removeObserver(observer)
            viewModel.viewModelScope.cancel()
            shadowOf(Looper.getMainLooper()).idle()
            graph.close()
            context.deleteDatabase(ScheduleDbHelper.DATABASE_NAME)
        }
    }
}
