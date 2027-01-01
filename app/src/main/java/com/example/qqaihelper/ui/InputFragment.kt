package com.example.qqaihelper.ui

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.database.Cursor
import android.net.Uri
import android.provider.OpenableColumns
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.ProgressBar
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.doOnLayout
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import androidx.core.content.FileProvider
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
import com.example.qqaihelper.input.AudioRecordingController
import com.example.qqaihelper.input.AudioInputController
import com.example.qqaihelper.input.AudioInputState
import com.example.qqaihelper.input.CameraInputController
import com.example.qqaihelper.input.CloudAudioTranscriber
import com.example.qqaihelper.input.AudioTranscriber
import com.example.qqaihelper.input.LocalWhisperTranscriber
import com.example.qqaihelper.input.WhisperModelStore
import com.example.qqaihelper.data.StorageUsage
import com.example.qqaihelper.input.ImagePayloadPreparer
import com.example.qqaihelper.tools.DocumentFormat
import com.example.qqaihelper.tools.DocumentPreviewSession
import com.example.qqaihelper.tools.AmbiguousDocumentToolException
import com.example.qqaihelper.tools.DocumentToolUnavailableException
import com.example.qqaihelper.tools.DocxPreviewException
import com.example.qqaihelper.tools.ToolRepository
import com.example.qqaihelper.tools.showDocxPreviewDialog
import com.example.qqaihelper.tools.showPdfPreviewDialog
import java.io.IOException
import kotlinx.coroutines.CancellationException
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
    private var chooseApprovedImageTool = false
    private val imagePicker = registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri == null) {
            chooseApprovedImageTool = false
        } else if (cameraInput?.pendingName == null) {
            if (chooseApprovedImageTool) {
                chooseApprovedImageTool = false
                chooseAndRunImageTool(uri)
            } else galleryImageInput?.select(uri)
        }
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
    private var audioRecorder: AudioRecordingController? = null
    private var recordedAudioFile: java.io.File? = null
    private val microphonePermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) startAudioRecording() else view?.findViewById<TextView>(R.id.analysisResult)
            ?.setText(R.string.audio_permission_denied)
    }
    private val audioPicker = registerForActivityResult(AudioPicker()) { uri ->
        if (uri?.scheme == "content") configureAudio(uri)
    }
    private val whisperModelPicker = registerForActivityResult(object : ActivityResultContracts.OpenDocument() {
        override fun createIntent(context: Context, input: Array<String>): Intent =
            super.createIntent(context, input).addCategory(Intent.CATEGORY_OPENABLE)
    }) { uri -> if (uri != null) importWhisperModel(uri) }
    private var documentJob: Job? = null
    private var learningJob: Job? = null
    private var documentDialog: AlertDialog? = null
    private val unknownDocumentPicker = registerForActivityResult(object : ActivityResultContracts.OpenDocument() {
        override fun createIntent(context: Context, input: Array<String>): Intent =
            super.createIntent(context, input).addCategory(Intent.CATEGORY_OPENABLE)
    }) { uri -> if (uri != null) inspectUnknownDocument(uri) }
    private val documentPicker = registerForActivityResult(object : ActivityResultContracts.OpenDocument() {
        override fun createIntent(context: Context, input: Array<String>): Intent =
            super.createIntent(context, input).addCategory(Intent.CATEGORY_OPENABLE)
    }) { uri ->
        if (uri != null) openDocument(uri)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        cameraInput = CameraInputController(requireContext(), savedInstanceState?.getString(KEY_PENDING_CAPTURE))
        audioRecorder = AudioRecordingController.platform(requireContext().applicationContext)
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
        result.doAfterTextChanged { text ->
            result.isVisible = !text.isNullOrBlank()
            // Keep the stop control on screen while recording.
            if (result.isVisible && audioRecorder?.isRecording != true) result.doOnLayout {
                result.requestRectangleOnScreen(android.graphics.Rect(0, 0, result.width, result.lineHeight * 2))
            }
        }
        view.findViewById<View>(R.id.manualInputSecurity).setOnClickListener {
            startActivity(Intent(requireContext(), SecuritySettingsActivity::class.java))
        }

        val appContext = requireContext().applicationContext
        val appGraph = HomeActivity.graphFor(requireContext())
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
            recognizerFor = { endpoint -> OpenAiImageRecognizer(endpoint, appGraph.modelUsageReporter()) },
            submitText = viewModel::tryAnalyzeText,
            submitRows = viewModel::tryAnalyzeImageRows,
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
        view.findViewById<MaterialButton>(R.id.pickImageToolButton).setOnClickListener {
            if (isLoading()) return@setOnClickListener
            if (!HomeActivity.graphFor(requireContext()).thirdPartyToolPolicy.isEnabled()) {
                result.setText(R.string.learn_document_format_disabled)
                return@setOnClickListener
            }
            chooseApprovedImageTool = true
            try {
                imagePicker.launch("image/*")
            } catch (_: ActivityNotFoundException) {
                chooseApprovedImageTool = false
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
        view.findViewById<MaterialButton>(R.id.recordAudioButton).setOnClickListener {
            val recorder = audioRecorder ?: return@setOnClickListener
            if (recorder.isRecording) stopAudioRecording()
            else if (!isLoading()) {
                cleanupRecordedAudio()
                microphonePermission.launch(android.Manifest.permission.RECORD_AUDIO)
            }
        }
        view.findViewById<MaterialButton>(R.id.importWhisperModelButton).setOnClickListener {
            try {
                whisperModelPicker.launch(arrayOf("application/octet-stream", "application/x-binary", "*/*"))
            } catch (_: ActivityNotFoundException) {
                result.setText(R.string.audio_model_import_failed)
            }
        }
        input.doAfterTextChanged { updateControls(view) }
        button.setOnClickListener {
            ViewCompat.getWindowInsetsController(input)?.hide(WindowInsetsCompat.Type.ime())
            input.clearFocus()
            viewModel.analyzeText(input.text?.toString().orEmpty())
        }
        pickDocx.setOnClickListener {
            try {
                documentPicker.launch(DocumentFormat.pickerMimeTypes())
            } catch (_: ActivityNotFoundException) {
                result.setText(R.string.docx_open_failed)
            }
        }
        view.findViewById<MaterialButton>(R.id.learnDocumentFormatButton).setOnClickListener {
            val graph = HomeActivity.graphFor(requireContext())
            if (!graph.thirdPartyToolPolicy.isEnabled()) {
                result.setText(R.string.learn_document_format_disabled)
                return@setOnClickListener
            }
            try {
                unknownDocumentPicker.launch(arrayOf("*/*"))
            } catch (_: ActivityNotFoundException) {
                result.setText(R.string.docx_open_failed)
            }
        }
        viewModel.state.observe(viewLifecycleOwner) { state ->
            updateControls(view)
            result.text = when (state) {
                is AnalysisState.Loading -> getString(R.string.input_analyzing)
                is AnalysisState.Success -> getString(R.string.manual_input_created, state.itemIds.size)
                is AnalysisState.Draft -> getString(R.string.manual_input_draft)
                is AnalysisState.DocumentResult -> getString(
                    R.string.batch_analysis_result, state.itemIds.size, state.draftIds.size
                )
                is AnalysisState.Ignored -> getString(R.string.manual_input_ignored)
                is AnalysisState.Error -> state.message.takeUnless {
                    it.isBlank() || it == getString(R.string.manual_input_failure_fallback)
                } ?: getString(R.string.manual_input_failed)
                else -> ""
            }
        }
    }

    private fun startAudioRecording() {
        val root = view ?: return
        if (isLoading()) return
        try {
            recordedAudioFile = checkNotNull(audioRecorder).start()
            root.findViewById<TextView>(R.id.analysisResult).setText(R.string.audio_recording)
        } catch (failure: Exception) {
            cleanupRecordedAudio()
            root.findViewById<TextView>(R.id.analysisResult).setText(R.string.audio_record_failed)
        }
        updateControls(root)
    }

    private fun stopAudioRecording() {
        val root = view ?: return
        try {
            val file = checkNotNull(audioRecorder).stop()
            recordedAudioFile = file
            val uri = FileProvider.getUriForFile(requireContext(), "${requireContext().packageName}.fileprovider", file)
            configureAudio(uri)
        } catch (_: Exception) {
            cleanupRecordedAudio()
            root.findViewById<TextView>(R.id.analysisResult).setText(R.string.audio_record_failed)
        }
        updateControls(root)
    }

    private fun cleanupRecordedAudio() {
        recordedAudioFile?.delete()
        recordedAudioFile = null
    }

    private fun cleanupRecordedAudioIfIdle() {
        if (audioDialog?.isShowing != true && audioJob?.isActive != true) cleanupRecordedAudio()
    }

    private fun whisperModelStore(): WhisperModelStore = whisperModelStoreFor(requireContext().applicationContext)

    private fun importWhisperModel(uri: Uri) {
        val context = requireContext().applicationContext
        val root = view ?: return
        if (isLoading()) return
        learningJob = viewLifecycleOwner.lifecycleScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    val stream = context.contentResolver.openInputStream(uri)
                        ?: throw IOException("Model file cannot be opened")
                    whisperModelStoreFor(context).importModel(stream)
                }
                if (view === root) root.findViewById<TextView>(R.id.analysisResult)
                    .setText(R.string.audio_model_imported)
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if (view === root) root.findViewById<TextView>(R.id.analysisResult)
                    .setText(R.string.audio_model_import_failed)
            } finally {
                learningJob = null
                if (view === root) updateControls(root)
            }
        }
        updateControls(root)
    }

    private fun whisperModelStoreFor(context: Context): WhisperModelStore =
        WhisperModelStore(
            java.io.File(context.filesDir, "whisper-models"),
            appUsageBytes = { StorageUsage.measure(context).appBytes },
        )

    private fun configureAudio(uri: Uri) {
        val root = view ?: return
        if (isLoading()) return
        val context = requireContext()
        val localAvailable = whisperModelStore().verifiedModel() != null
        if (localAvailable) {
            audioDialog = AlertDialog.Builder(context)
                .setTitle(R.string.audio_provider_title)
                .setItems(arrayOf(getString(R.string.audio_provider_local), getString(R.string.audio_provider_cloud))) { _, choice ->
                    if (choice == 0) {
                        if (view === root && !isLoading()) {
                            transcribeAudio(
                                root, uri,
                                LocalWhisperTranscriber(
                                    context,
                                    whisperModelStore(),
                                    HomeActivity.graphFor(context).modelUsageReporter(),
                                ),
                            )
                        }
                    } else configureCloudAudio(root, uri, context)
                }
                .setNegativeButton(android.R.string.cancel, null)
                .create().also { dialog ->
                    dialog.setOnDismissListener {
                        if (audioDialog === dialog) { audioDialog = null; cleanupRecordedAudioIfIdle() }
                    }
                    dialog.show()
                }
        } else {
            configureCloudAudio(root, uri, context)
        }
    }

    private fun configureCloudAudio(root: View, uri: Uri, context: Context) {
        audioDialog = showAudioServiceConfig(
            context,
            onDismiss = {
                if (audioDialog?.isShowing != true && audioJob?.isActive != true) {
                    audioDialog = null
                    cleanupRecordedAudio()
                }
            },
            onContinue = { endpoint, key, model ->
                if (view !== root || !viewLifecycleOwner.lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)) {
                    return@showAudioServiceConfig
                }
                val resolver = context.applicationContext.contentResolver
                val provider = CloudAudioTranscriber(
                    endpoint, key, model, resolver::openInputStream,
                    onUsage = HomeActivity.graphFor(context).modelUsageReporter(),
                )
                val destination = provider.destination
                if (destination == null) {
                    root.findViewById<TextView>(R.id.analysisResult).setText(R.string.audio_invalid_config)
                    return@showAudioServiceConfig
                }
                audioDialog = showAudioUploadConsent(
                    context,
                    destination,
                    onDismiss = {
                        if (audioDialog?.isShowing != true && audioJob?.isActive != true) {
                            audioDialog = null
                            cleanupRecordedAudio()
                        }
                    },
                    onConfirm = {
                        if (view === root && !isLoading()) transcribeAudio(root, uri, provider)
                    },
                )
            },
        )
    }

    private fun transcribeAudio(root: View, uri: Uri, provider: AudioTranscriber) {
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
                cleanupRecordedAudio()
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

    private fun inspectUnknownDocument(uri: Uri) {
        val root = view ?: return
        if (isLoading()) return
        val context = requireContext().applicationContext
        learningJob = viewLifecycleOwner.lifecycleScope.launch {
            try {
                val metadata = withContext(Dispatchers.IO) {
                    val mime = context.contentResolver.getType(uri)
                    val displayName = context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                        ?.use { cursor -> if (cursor.moveToFirst()) cursor.getString(0) else null }
                    mime to displayName
                }
                val extension = DocumentFormat.extensionFromDisplayName(metadata.second)
                val format = DocumentFormat.forMimeType(metadata.first) ?: DocumentFormat.forExtension(extension)
                if (format != null) {
                    learningJob = null
                    openDocument(uri)
                } else if (extension == null) {
                    root.findViewById<TextView>(R.id.analysisResult).setText(R.string.learn_document_format_unavailable)
                } else {
                    val graph = HomeActivity.graphFor(context)
                    val learnedTool = if (graph.thirdPartyToolPolicy.isEnabled()) {
                        com.example.qqaihelper.tools.FormatRouter(
                            graph.toolRepository, includeBuiltins = false, includeThirdParty = true,
                        ).route(extension)
                    } else null
                    if (learnedTool == null) showLearningDescriptionDialog(extension)
                    else openLearnedDocument(uri, extension)
                }
            } catch (_: SecurityException) {
                root.findViewById<TextView>(R.id.analysisResult).setText(R.string.docx_open_failed)
            } finally {
                learningJob = null
                if (view === root) updateControls(root)
            }
        }
    }

    private suspend fun openLearnedDocument(uri: Uri, extension: String) {
        val root = view ?: return
        val context = requireContext().applicationContext
        try {
            val preview = HomeActivity.graphFor(context).documentAdapter(extension).parse(context.contentResolver, uri)
            val session = DocumentPreviewSession(uri.toString(), preview)
            try {
                documentDialog = showDocxPreviewDialog(requireContext(), session) { document ->
                    viewModel.analyzeConfirmedDocument(document.text, document.documentUri)
                }
            } catch (failure: RuntimeException) {
                session.close()
                throw failure
            }
        } catch (_: Exception) {
            root.findViewById<TextView>(R.id.analysisResult).setText(R.string.learn_document_format_failed)
        }
    }

    private fun showLearningDescriptionDialog(extension: String) {
        val context = requireContext()
        val input = EditText(context).apply {
            hint = getString(R.string.learn_document_format_description_hint)
            maxLines = 3
        }
        val container = android.widget.LinearLayout(context).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            setPadding(48, 0, 48, 0)
            addView(TextView(context).apply {
                text = getString(R.string.learn_document_format_prompt)
                setPadding(0, 0, 0, 16)
            })
            addView(input)
        }
        val dialog = AlertDialog.Builder(context)
            .setTitle(getString(R.string.learn_document_format_description_title) + " (.$extension)")
            .setView(container)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.learn_document_format_start, null)
            .create()
        dialog.setOnShowListener {
            val positive = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
            positive.isEnabled = input.text?.isNotBlank() == true
            input.doAfterTextChanged { positive.isEnabled = it?.isNotBlank() == true }
            positive.setOnClickListener {
                val brief = input.text?.toString().orEmpty()
                dialog.dismiss()
                startLearning(extension, brief)
            }
        }
        dialog.show()
    }

    private fun startLearning(extension: String, briefDescription: String) {
        val root = view ?: return
        if (isLoading()) return
        val result = root.findViewById<TextView>(R.id.analysisResult)
        result.setText(R.string.learn_document_format_progress)
        learningJob = viewLifecycleOwner.lifecycleScope.launch {
            try {
                HomeActivity.graphFor(requireContext()).toolLearningAgent.propose(extension, briefDescription)
                result.setText(R.string.learn_document_format_pending)
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                result.setText(R.string.learn_document_format_failed)
            } finally {
                learningJob = null
                if (view === root) updateControls(root)
            }
        }
        updateControls(root)
    }

    private data class ImageToolChoice(val tool: ToolRepository.Tool, val extension: String)

    private fun chooseAndRunImageTool(uri: Uri) {
        val root = view ?: return
        if (isLoading()) return
        val context = requireContext().applicationContext
        documentJob = viewLifecycleOwner.lifecycleScope.launch {
            try {
                val choices = withContext(Dispatchers.IO) {
                    val mime = context.contentResolver.getType(uri)?.lowercase()
                    val name = context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                        ?.use { cursor -> if (cursor.moveToFirst()) cursor.getString(0) else null }
                    val candidates = when (mime) {
                        "image/jpeg", "image/jpg" -> setOf("jpg", "jpeg")
                        "image/png" -> setOf("png")
                        "image/webp" -> setOf("webp")
                        else -> name?.substringAfterLast('.', "")?.lowercase()?.let(::setOf).orEmpty()
                    }
                    val graph = HomeActivity.graphFor(context)
                    if (!graph.thirdPartyToolPolicy.isEnabled()) emptyList()
                    else graph.toolRepository.listByLru().flatMap { tool ->
                        if (tool.builtin || tool.status != ToolRepository.STATUS_NORMAL) emptyList()
                        else tool.extensions.filter { it in candidates }.map { ImageToolChoice(tool, it) }
                    }
                }
                if (choices.isEmpty()) {
                    root.findViewById<TextView>(R.id.analysisResult).setText(R.string.image_tool_none)
                    return@launch
                }
                val labels = choices.map { "${it.tool.name} (.${it.extension})" }.toTypedArray()
                AlertDialog.Builder(requireContext())
                    .setTitle(R.string.image_use_approved_tool)
                    .setItems(labels) { _, index -> runImageTool(uri, choices[index]) }
                    .setNegativeButton(android.R.string.cancel, null)
                    .show()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                root.findViewById<TextView>(R.id.analysisResult).setText(R.string.image_tool_none)
            } finally {
                documentJob = null
                if (view === root) updateControls(root)
            }
        }
        updateControls(root)
    }

    private fun runImageTool(uri: Uri, choice: ImageToolChoice) {
        val root = view ?: return
        val context = requireContext().applicationContext
        if (isLoading()) return
        val result = root.findViewById<TextView>(R.id.analysisResult)
        documentJob = viewLifecycleOwner.lifecycleScope.launch {
            var session: DocumentPreviewSession? = null
            try {
                val graph = HomeActivity.graphFor(context)
                val adapter = graph.documentAdapter(choice.extension, selectedToolId = choice.tool.id)
                val preview = adapter.parse(context.contentResolver, uri)
                session = DocumentPreviewSession(uri.toString(), preview)
                documentDialog = showDocxPreviewDialog(requireContext(), session) { document ->
                    viewModel.analyzeConfirmedDocument(document.text, document.documentUri)
                }.also { dialog ->
                    dialog.setOnDismissListener {
                        if (documentDialog === dialog) documentDialog = null
                    }
                }
                session = null // dialog now owns and closes the preview session
            } catch (failure: DocumentToolUnavailableException) {
                result.text = getString(R.string.document_tool_unavailable, failure.extension)
            } catch (failure: DocxPreviewException) {
                result.setText(if (failure.reason == DocxPreviewException.Reason.RUNTIME_UNAVAILABLE) {
                    R.string.docx_runtime_unavailable
                } else R.string.docx_open_failed)
            } catch (_: IOException) {
                result.setText(R.string.docx_open_failed)
            } finally {
                session?.close()
                documentJob = null
                if (view === root) updateControls(root)
            }
        }
        updateControls(root)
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

    private fun isLoading() = documentJob?.isActive == true || learningJob?.isActive == true || audioJob?.isActive == true || audioRecorder?.isRecording == true ||
        viewModel.state.value is AnalysisState.Loading

    override fun onResume() {
        super.onResume()
        view?.let(::updateControls)
    }

    private fun updateControls(root: View) {
        val loading = isLoading()
        val toolsAllowed = HomeActivity.graphFor(requireContext()).thirdPartyToolPolicy.isEnabled()
        root.findViewById<View>(R.id.manualInputToolsHint).isVisible = !toolsAllowed
        root.findViewById<View>(R.id.manualInputSecurity).isEnabled = !loading
        val cameraAvailable = !loading && cameraInput?.pendingName == null
        root.findViewById<MaterialButton>(R.id.pickImageButton).isEnabled = cameraAvailable
        root.findViewById<MaterialButton>(R.id.takeImageButton).isEnabled = cameraAvailable
        root.findViewById<MaterialButton>(R.id.pickImageToolButton).isEnabled = !loading && toolsAllowed
        root.findViewById<ProgressBar>(R.id.analysisProgress).visibility = if (loading) View.VISIBLE else View.GONE
        root.findViewById<MaterialButton>(R.id.pickAudioButton).isEnabled = !loading
        root.findViewById<MaterialButton>(R.id.recordAudioButton).apply {
            isEnabled = !loading || audioRecorder?.isRecording == true
            setText(if (audioRecorder?.isRecording == true) R.string.audio_record_stop else R.string.audio_record_start)
        }
        root.findViewById<MaterialButton>(R.id.importWhisperModelButton).isEnabled = !loading
        root.findViewById<MaterialButton>(R.id.pickDocxButton).isEnabled = !loading
        root.findViewById<MaterialButton>(R.id.learnDocumentFormatButton).isEnabled = !loading && toolsAllowed
        root.findViewById<MaterialButton>(R.id.learnDocumentFormatButton).alpha = if (toolsAllowed) 1f else 0.55f
        root.findViewById<MaterialButton>(R.id.pickImageToolButton).alpha = if (toolsAllowed) 1f else 0.55f
        root.findViewById<MaterialButton>(R.id.analyzeButton).isEnabled = !loading &&
            !root.findViewById<TextInputEditText>(R.id.inputEditText).text.isNullOrBlank()
    }

    override fun onDestroyView() {
        galleryImageInput?.close()
        galleryImageInput = null
        audioJob?.cancel()
        audioController?.close()
        audioRecorder?.cancel()
        cleanupRecordedAudio()
        audioController = null
        audioRecorder = null
        audioDialog?.dismiss()
        audioDialog = null
        documentJob?.cancel()
        learningJob?.cancel()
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
