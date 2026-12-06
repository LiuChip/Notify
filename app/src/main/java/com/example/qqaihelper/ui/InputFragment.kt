package com.example.qqaihelper.ui

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ProgressBar
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.lifecycleScope
import androidx.fragment.app.Fragment
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import com.example.qqaihelper.HomeActivity
import com.example.qqaihelper.R
import com.example.qqaihelper.agent.TermuxPythonRunner
import com.example.qqaihelper.tools.BuiltInDocxScript
import com.example.qqaihelper.tools.DocumentPreviewSession
import com.example.qqaihelper.tools.DocxDocumentAdapter
import com.example.qqaihelper.tools.DocxPreviewException
import com.example.qqaihelper.tools.showDocxPreviewDialog
import java.io.File
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.google.android.material.button.MaterialButton
import com.google.android.material.textfield.TextInputEditText

/** 文字录入页；生命周期之外的协调器与 SQLite 访问由 AppGraph 统一持有。 */
class InputFragment : Fragment() {
    private val viewModel: InputViewModel by lazy {
        val graph = HomeActivity.graphFor(requireContext())
        @Suppress("UNCHECKED_CAST")
        ViewModelProvider(this, object : ViewModelProvider.Factory {
            override fun <T : ViewModel> create(modelClass: Class<T>): T =
                InputViewModel(graph.analysisCoordinator, graph.decisionApplier) {
                    graph.items.queryEffective(graph.clock.now())
                } as T
        })[InputViewModel::class.java]
    }

    private var documentJob: Job? = null
    private var documentDialog: AlertDialog? = null
    private val documentPicker = registerForActivityResult(object : ActivityResultContracts.OpenDocument() {
        override fun createIntent(context: Context, input: Array<String>): Intent =
            super.createIntent(context, input).addCategory(Intent.CATEGORY_OPENABLE)
    }) { uri ->
        if (uri != null) openDocument(uri)
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View = inflater.inflate(R.layout.fragment_input, container, false)

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        val input = view.findViewById<TextInputEditText>(R.id.inputEditText)
        val button = view.findViewById<MaterialButton>(R.id.analyzeButton)
        val result = view.findViewById<TextView>(R.id.analysisResult)

        val pickDocx = view.findViewById<MaterialButton>(R.id.pickDocxButton)
        input.doAfterTextChanged { updateControls(view) }
        button.setOnClickListener { viewModel.analyzeText(input.text?.toString().orEmpty()) }
        pickDocx.setOnClickListener {
            try {
                documentPicker.launch(arrayOf(DOCX_MIME))
            } catch (_: ActivityNotFoundException) {
                result.setText(R.string.docx_open_failed)
            }
        }
        viewModel.state.observe(viewLifecycleOwner) { state ->
            updateControls(view)
            result.text = when (state) {
                is AnalysisState.Success -> "已创建 ${state.itemIds.size} 条"
                is AnalysisState.Draft -> "已转入草稿"
                is AnalysisState.Ignored -> "已忽略（仅记录审计）"
                is AnalysisState.Error -> state.message
                else -> ""
            }
        }
    }

    private fun openDocument(uri: Uri) {
        val root = view ?: return
        if (documentJob?.isActive == true || viewModel.state.value is AnalysisState.Loading) return
        val context = requireContext().applicationContext
        val result = root.findViewById<TextView>(R.id.analysisResult)
        result.text = ""
        documentJob = viewLifecycleOwner.lifecycleScope.launch {
            try {
                val script = withContext(Dispatchers.IO) {
                    BuiltInDocxScript(File(context.noBackupFilesDir, "builtin-tools"), context.assets).install()
                }
                val preview = DocxDocumentAdapter(
                    File(context.cacheDir, "document-previews"), script, TermuxPythonRunner()
                ).parse(context.contentResolver, uri)
                val session = DocumentPreviewSession(uri.toString(), preview)
                try {
                    documentDialog = showDocxPreviewDialog(requireContext(), session) { document ->
                        viewModel.analyzeConfirmedDocument(document.text, document.documentUri)
                    }
                } catch (failure: RuntimeException) {
                    session.close()
                    throw failure
                }
            } catch (failure: DocxPreviewException) {
                result.setText(if (failure.reason == DocxPreviewException.Reason.RUNTIME_UNAVAILABLE) {
                    R.string.docx_runtime_unavailable
                } else {
                    R.string.docx_open_failed
                })
            } catch (_: IOException) {
                result.setText(R.string.docx_open_failed)
            } finally {
                documentJob = null
                if (view === root) updateControls(root)
            }
        }
        updateControls(root)
    }

    private fun updateControls(root: View) {
        val loading = documentJob?.isActive == true || viewModel.state.value is AnalysisState.Loading
        root.findViewById<ProgressBar>(R.id.analysisProgress).visibility = if (loading) View.VISIBLE else View.GONE
        root.findViewById<MaterialButton>(R.id.pickDocxButton).isEnabled = !loading
        root.findViewById<MaterialButton>(R.id.analyzeButton).isEnabled = !loading &&
            !root.findViewById<TextInputEditText>(R.id.inputEditText).text.isNullOrBlank()
    }

    override fun onDestroyView() {
        documentJob?.cancel()
        documentDialog?.dismiss()
        documentDialog = null
        super.onDestroyView()
    }

    private companion object {
        const val DOCX_MIME = "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
    }
}
