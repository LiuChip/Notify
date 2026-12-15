package com.example.qqaihelper.ui

import androidx.annotation.MainThread
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.qqaihelper.ai.AnalysisCoordinator
import com.example.qqaihelper.ai.DecisionApplier
import com.example.qqaihelper.data.AnalysisRequest
import com.example.qqaihelper.data.InputSource
import com.example.qqaihelper.data.Item
import com.example.qqaihelper.input.MAX_IMAGE_ROWS
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

sealed class AnalysisState {
    object Idle : AnalysisState()
    object Loading : AnalysisState()
    data class Success(val itemIds: List<Long>) : AnalysisState()
    data class Draft(val draftId: Long) : AnalysisState()
    data class DocumentResult(val itemIds: List<Long>, val draftIds: List<Long>) : AnalysisState()
    /** No item or draft was created. The decision is still visible in the audit log. */
    object Ignored : AnalysisState()
    data class Error(val message: String) : AnalysisState()
}

/** All text input paths share a coordinator and a decision applier. */
class InputViewModel(
    private val coordinator: AnalysisCoordinator,
    private val applier: DecisionApplier,
    private val effectiveItems: () -> List<Item>
) : ViewModel() {
    private val _state = MutableLiveData<AnalysisState>(AnalysisState.Idle)
    val state: LiveData<AnalysisState> = _state

    @MainThread
    fun analyzeText(text: String) {
        tryAnalyzeText(text)
    }

    /** Returns true once the normal text analysis is admitted, not when it finishes. */
    @MainThread
    internal fun tryAnalyzeText(text: String): Boolean = tryAnalyze(InputSource.TEXT, text, null)

    @MainThread
    fun analyzeConfirmedDocument(text: String, documentUri: String) {
        tryAnalyze(InputSource.DOCUMENT, text, documentUri)
    }

    @MainThread
    internal fun analyzeConfirmedPdf(chunks: List<String>, documentUri: String) {
        val requests = chunks.map { AnalysisRequest(InputSource.DOCUMENT, it, null, null, documentUri) }
        if (requests.isNotEmpty()) analyzeBatch(requests)
    }

    /** Explicitly opted-in, edited image rows use the same all-or-nothing write as PDF chunks. */
    @MainThread
    internal fun tryAnalyzeImageRows(rows: List<String>): Boolean {
        if (rows.size !in 2..MAX_IMAGE_ROWS || rows.any { it.isBlank() }) return false
        return analyzeBatch(rows.map { AnalysisRequest(InputSource.TEXT, it, null, null, null) })
    }

    private fun analyzeBatch(requests: List<AnalysisRequest>): Boolean = launchAnalysis {
        val attempt = coordinator.analyzeDocumentChunks(requests)
        val results = withContext(Dispatchers.IO) {
            applier.applyDocumentBatch(attempt.decisions) { ensureActive() }.also {
                attempt.profileExposures.forEach(coordinator::recordExposure)
            }
        }
        val itemIds = results.flatMap { it.itemIds }
        val draftIds = results.mapNotNull { it.draftId }
        if (itemIds.isEmpty() && draftIds.isEmpty()) AnalysisState.Ignored
        else AnalysisState.DocumentResult(itemIds, draftIds)
    }

    @MainThread
    private fun tryAnalyze(source: InputSource, text: String, documentUri: String?): Boolean {
        if (text.isBlank()) return false
        val request = AnalysisRequest(source, text, null, null, documentUri)
        return launchAnalysis {
            val analysis = coordinator.analyze(request)
            val result = withContext(Dispatchers.IO) {
                applier.apply(request, analysis.decision, effectiveItems())
            }
            when {
                result.itemIds.isNotEmpty() -> AnalysisState.Success(result.itemIds)
                result.draftId != null -> AnalysisState.Draft(result.draftId)
                else -> AnalysisState.Ignored
            }
        }
    }

    @MainThread
    private fun launchAnalysis(analyze: suspend () -> AnalysisState): Boolean {
        if (_state.value is AnalysisState.Loading) return false
        _state.value = AnalysisState.Loading
        viewModelScope.launch {
            try {
                _state.value = analyze()
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                _state.value = AnalysisState.Error(error.message ?: "分析失败，请重试")
            }
        }
        return true
    }
}
