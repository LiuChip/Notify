package com.example.qqaihelper.input

import com.example.qqaihelper.ai.AnalysisCoordinator
import com.example.qqaihelper.ai.DecisionApplier
import com.example.qqaihelper.data.AnalysisRequest
import com.example.qqaihelper.data.InputSource
import com.example.qqaihelper.data.Item

/** Confirmed audio is analyzed as text; the original file URI is not sent to the model. */
internal class AudioAnalysis(
    private val coordinator: AnalysisCoordinator,
    private val applier: DecisionApplier,
    private val effectiveItems: () -> List<Item>
) {
    suspend fun prepare(text: String): PreparedAudioAnalysis {
        val request = AnalysisRequest(InputSource.TEXT, text, null, null, null)
        val decision = coordinator.analyze(request).decision
        // Run the controller on an IO dispatcher: commit is synchronous and accesses SQLite.
        return PreparedAudioAnalysis { applier.apply(request, decision, effectiveItems()) }
    }
}
