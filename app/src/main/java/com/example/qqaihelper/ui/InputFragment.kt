package com.example.qqaihelper.ui

import android.content.ActivityNotFoundException
import android.content.ClipData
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
import com.example.qqaihelper.AiOptionsActivity
import com.example.qqaihelper.HomeActivity
import com.example.qqaihelper.R
import com.example.qqaihelper.ai.ImageModelSettings
import com.example.qqaihelper.ai.ImagePayload
import com.example.qqaihelper.ai.OpenAiImageRecognizer
import com.example.qqaihelper.input.AudioAnalysis
import com.example.qqaihelper.input.AudioInputController
import com.example.qqaihelper.input.AudioInputState
import com.example.qqaihelper.input.CameraInputController
import com.example.qqaihelper.input.CloudAudioTranscriber
import com.example.qqaihelper.input.ImagePayloadPreparer
import com.example.qqaihelper.tools.DocumentFormat
import com.example.qqaihelper.tools.DocumentPreviewSession
import com.example.qqaihelper.tools.AmbiguousDocumentToolException
import com.example.qqaihelper.tools.DocumentToolUnavailableException
import com.example.qqaihelper.tools.DocxPreviewException
import com.example.qqaihelper.tools.showDocxPreviewDialog
import com.example.qqaihelper.tools.showPdfPreviewDialog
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

    private var galleryImageInput: GalleryImageInput? = null
    private val imagePicker = registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null && cameraInput?.pendingName == null) galleryImageInput?.select(uri)
    }
    private var cameraInput: CameraInputController? = null
    private val cameraPicker = registerForActivityResult(object : ActivityResultContracts.TakePicture() {
        override fun createIntent(context: Context, input: Uri): Intent =
            super.createIntent(context, input).apply {
                clipData = ClipData.newRawUri("capture", input)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            }
    }) { saved ->
        val camera = cameraInput ?: return@registerForActivityResult
        if (camera.pendingName == null) return@registerForActivityResult
        val capture = camera.complete(saved)
        val flow = galleryImageInput
        if (capture != null) {
            if (flow != null) flow.selectCapture(capture) else capture.close()
        } else if (saved) {
            view?.findViewById<TextView>(R.id.analysisResult)?.setText(R.string.image_read_failed)
        }
        view?.let(::updateControls)
    }

    private var audioController: AudioInputController? = null
    private var audioDialog: AlertDialog? = null
    private var audioJob: Job? = null
    private val audioPicker = registerForActivityResult(AudioPicker()) { uri ->
        if (uri?.scheme == "content") configureAudio(uri)
    }
    private var documentJob: Job? = null
    private var documentDialog: AlertDialog? = null
    private val documentPicker = registerForActivityResult(object : ActivityResultContracts.OpenDocument() {
        override fun createIntent(context: Context, input: Array<String>): Intent =
            super.createIntent(context, input).addCategory(Intent.CATEGORY_OPENABLE)
    }) { uri ->
        if (uri != null) openDocument(uri)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        cameraInput = CameraInputController(requireContext(), savedInstanceState?.getString(KEY_PENDING_CAPTURE))
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        cameraInput?.pendingName?.let { outState.putString(KEY_PENDING_CAPTURE, it) }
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

        val appContext = requireContext().applicationContext
        val imageSettings = ImageModelSettings(appContext)
        galleryImageInput = GalleryImageInput(
            context = requireContext(),
            scope = viewLifecycleOwner.lifecycleScope,
            privateDirectory = appContext.cacheDir,
            resolveEndpoint = { (imageSettings.resolve() as? ImageModelSettings.Resolution.Ready)?.endpoint },
            openSource = appContext.contentResolver::openInputStream,
            preparePayload = { stream ->
                val prepared = ImagePayloadPreparer().prepare(stream)
                ImagePayload(prepared.mimeType, prepared.bytes)
            },
            recognizerFor = { OpenAiImageRecognizer(it) },
            submitText = viewModel::tryAnalyzeText,
            showFailure = { result.setText(it) },
            openSettings = { startActivity(Intent(requireContext(), AiOptionsActivity::class.java)) },
        )
        view.findViewById<MaterialButton>(R.id.pickImageButton).setOnClickListener {
            try {
                imagePicker.launch("image/*")
            } catch (_: ActivityNotFoundException) {
                result.setText(R.string.image_read_failed)
            }
        }
        view.findViewById<MaterialButton>(R.id.takeImageButton).setOnClickListener {
            val camera = cameraInput ?: return@setOnClickListener
            if (camera.pendingName != null) return@setOnClickListener
            galleryImageInput?.cancelSelection()
            try {
                cameraPicker.launch(camera.prepare())
            } catch (_: ActivityNotFoundException) {
                camera.complete(false)
                result.setText(R.string.image_camera_failed)
            } catch (_: IOException) {
                camera.complete(false)
                result.setText(R.string.image_camera_failed)
            } catch (_: SecurityException) {
                camera.complete(false)
                result.setText(R.string.image_camera_failed)
            }
            updateControls(view)
        }
        val pickDocx = view.findViewById<MaterialButton>(R.id.pickDocxButton)
        view.findViewById<MaterialButton>(R.id.pickAudioButton).setOnClickListener {
            try {
                audioPicker.launch(Unit)
            } catch (_: ActivityNotFoundException) {
                result.setText(R.string.audio_failed)
            }
        }
        input.doAfterTextChanged { updateControls(view) }
        button.setOnClickListener { viewModel.analyzeText(input.text?.toString().orEmpty()) }
        pickDocx.setOnClickListener {
            try {
                documentPicker.launch(DocumentFormat.pickerMimeTypes())
            } catch (_: ActivityNotFoundException) {
                result.setText(R.string.docx_open_failed)
            }
        }
        viewModel.state.observe(viewLifecycleOwner) { state ->
            updateControls(view)
            result.text = when (state) {
                is AnalysisState.Success -> "已创建 ${state.itemIds.size} 条"
                is AnalysisState.Draft -> "已转入草稿"
                is AnalysisState.DocumentResult -> getString(
                    R.string.pdf_analysis_result, state.itemIds.size, state.draftIds.size
                )
                is AnalysisState.Ignored -> "已忽略（仅记录审计）"
                is AnalysisState.Error -> state.message
                else -> ""
            }
        }
    }

    private fun configureAudio(uri: Uri) {
        val root = view ?: return
        if (isLoading()) return
        val context = requireContext()
        val result = root.findViewById<TextView>(R.id.analysisResult)
        audioDialog = showAudioServiceConfig(context) { endpoint, key, model ->
            if (view !== root || !viewLifecycleOwner.lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)) return@showAudioServiceConfig
            val resolver = context.applicationContext.contentResolver
            val provider = CloudAudioTranscriber(endpoint, key, model, resolver::openInputStream)
            val destination = provider.destination
            if (destination == null) {
                result.setText(R.string.audio_invalid_config)
                return@showAudioServiceConfig
            }
            audioDialog = showAudioUploadConsent(context, destination) {
                if (view === root && !isLoading()) transcribeAudio(root, uri, provider)
            }.also { dialog ->
                dialog.setOnDismissListener { if (audioDialog === dialog) audioDialog = null }
            }
        }
    }

    private fun transcribeAudio(root: View, uri: Uri, provider: CloudAudioTranscriber) {
        val graph = HomeActivity.graphFor(requireContext())
        val analysis = AudioAnalysis(graph.analysisCoordinator, graph.decisionApplier) {
            graph.items.queryEffective(graph.clock.now())
        }
        val result = root.findViewById<TextView>(R.id.analysisResult)
        result.text = ""
        audioJob = viewLifecycleOwner.lifecycleScope.launch(start = kotlinx.coroutines.CoroutineStart.LAZY) {
            try {
                AudioInputController(provider, analysis::prepare, Dispatchers.IO).use { controller ->
                    audioController = controller
                    controller.requestTranscription(uri)?.join()
                    val preview = controller.state.value as? AudioInputState.Preview
                    if (preview == null) result.setText(R.string.audio_failed)
                    else showAudioReview(preview, controller, result)
                }
            } finally {
                audioController = null
                audioJob = null
                if (view === root) updateControls(root)
            }
        }
        audioJob?.start()
        updateControls(root)
    }

    private suspend fun showAudioReview(preview: AudioInputState.Preview, controller: AudioInputController, result: TextView) {
        val reviewed = kotlinx.coroutines.CompletableDeferred<String?>()
        audioDialog = showAudioTranscriptPreview(requireContext(), preview.text) { reviewed.complete(it) }
            .also { dialog ->
                dialog.setOnDismissListener {
                    if (audioDialog === dialog) audioDialog = null
                    reviewed.complete(null)
                }
            }
        val text = reviewed.await() ?: return
        controller.editPreview(text)
        controller.confirmPreview()?.join()
        result.setText(if (controller.state.value is AudioInputState.Failed) R.string.audio_failed else R.string.audio_analyzed)
    }

    private fun openDocument(uri: Uri) {
        val root = view ?: return
        if (isLoading()) return
        val context = requireContext().applicationContext
        val result = root.findViewById<TextView>(R.id.analysisResult)
        result.text = ""
        documentJob = viewLifecycleOwner.lifecycleScope.launch {
            try {
                val format = withContext(Dispatchers.IO) {
                    uri.takeIf { it.scheme == "content" }
                        ?.let { context.contentResolver.getType(it) }
                        ?.let(DocumentFormat::forMimeType)
                } ?: run {
                    result.setText(R.string.docx_open_failed)
                    return@launch
                }
                val preview = HomeActivity.graphFor(context).documentAdapter(format)
                    .parse(context.contentResolver, uri)
                val session = DocumentPreviewSession(uri.toString(), preview)
                try {
                    documentDialog = if (format == DocumentFormat.PDF) {
                        showPdfPreviewDialog(requireContext(), session) { document ->
                            viewModel.analyzeConfirmedPdf(document.toAnalysisChunks(), document.documentUri)
                        }
                    } else {
                        showDocxPreviewDialog(requireContext(), session) { document ->
                            viewModel.analyzeConfirmedDocument(document.text, document.documentUri)
                        }
                    }
                } catch (failure: RuntimeException) {
                    session.close()
                    throw failure
                }
            } catch (failure: AmbiguousDocumentToolException) {
                result.text = getString(R.string.document_tool_ambiguous, failure.extension)
            } catch (failure: DocumentToolUnavailableException) {
                result.text = getString(R.string.document_tool_unavailable, failure.extension)
            } catch (failure: DocxPreviewException) {
                result.setText(if (failure.reason == DocxPreviewException.Reason.RUNTIME_UNAVAILABLE) {
                    R.string.docx_runtime_unavailable
                } else {
                    R.string.docx_open_failed
                })
            } catch (_: IOException) {
                result.setText(R.string.docx_open_failed)
            } catch (_: SecurityException) {
                result.setText(R.string.docx_open_failed)
            } finally {
                documentJob = null
                if (view === root) updateControls(root)
            }
        }
        updateControls(root)
    }

    private fun isLoading() = documentJob?.isActive == true || audioJob?.isActive == true ||
        viewModel.state.value is AnalysisState.Loading

    private fun updateControls(root: View) {
        val loading = isLoading()
        val cameraAvailable = cameraInput?.pendingName == null
        root.findViewById<MaterialButton>(R.id.pickImageButton).isEnabled = cameraAvailable
        root.findViewById<MaterialButton>(R.id.takeImageButton).isEnabled = cameraAvailable
        root.findViewById<ProgressBar>(R.id.analysisProgress).visibility = if (loading) View.VISIBLE else View.GONE
        root.findViewById<MaterialButton>(R.id.pickAudioButton).isEnabled = !loading
        root.findViewById<MaterialButton>(R.id.pickDocxButton).isEnabled = !loading
        root.findViewById<MaterialButton>(R.id.analyzeButton).isEnabled = !loading &&
            !root.findViewById<TextInputEditText>(R.id.inputEditText).text.isNullOrBlank()
    }

    override fun onDestroyView() {
        galleryImageInput?.close()
        galleryImageInput = null
        audioJob?.cancel()
        audioController?.close()
        audioController = null
        audioDialog?.dismiss()
        audioDialog = null
        documentJob?.cancel()
        documentDialog?.dismiss()
        documentDialog = null
        super.onDestroyView()
    }

    override fun onDestroy() {
        // A recreated Fragment will restore the pending filename and its ActivityResult key.
        // Only a permanently removed/finished owner may delete a still-pending capture here.
        if (isRemoving || activity?.isFinishing == true) cameraInput?.complete(false)
        cameraInput = null
        super.onDestroy()
    }

    private companion object {
        const val KEY_PENDING_CAPTURE = "pending_camera_capture_name"
    }
}
