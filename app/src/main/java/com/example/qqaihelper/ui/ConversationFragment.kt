package com.example.qqaihelper.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import android.os.Bundle
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.core.widget.doAfterTextChanged
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.example.qqaihelper.agent.ChatCapability
import com.example.qqaihelper.agent.ChatToolPolicy
import com.example.qqaihelper.HomeActivity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.collectLatest
import com.example.qqaihelper.R
import com.example.qqaihelper.data.ConversationMessage
import com.example.qqaihelper.data.ConversationStore
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.textfield.TextInputEditText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** AI conversation surface with history, streaming, editable turns and explicit attachments. */
class ConversationFragment : Fragment() {
    private val viewModel: ConversationViewModel by lazy {
        ViewModelProvider(this, object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                require(modelClass.isAssignableFrom(ConversationViewModel::class.java))
                val graph = HomeActivity.graphFor(requireContext())
                return ConversationViewModel(
                    requireActivity().application,
                    ConversationStore(requireContext()),
                    applier = graph.decisionApplier,
                    clock = graph.clock,
                    graph = graph,
                ) as T
            }
        })[ConversationViewModel::class.java]
    }

    private val pendingAttachments get() = viewModel.state.value.pendingFiles
    private var adapter: ConversationAdapter? = null
    private var list: RecyclerView? = null
    private var composer: TextInputEditText? = null
    private var attachmentPreview: TextView? = null
    private var attachmentButton: com.google.android.material.button.MaterialButton? = null
    private var sendButton: com.google.android.material.button.MaterialButton? = null
    private var emptyState: View? = null

    private var pickingSession: String? = null
    private var exportFile: Pair<String, String>? = null
    private val workspacePicker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val id = pickingSession
        pickingSession = null
        if (uri != null && id != null) transferFile(uri, id, null)
    }
    private val exportPicker = registerForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        val file = exportFile
        exportFile = null
        if (uri != null && file != null) transferFile(uri, file.first, file.second)
    }

    private val attachmentPicker = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) viewModel.attach(uris)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        pickingSession = savedInstanceState?.getString("workspace_import")
        val exportSession = savedInstanceState?.getString("workspace_export")
        val name = savedInstanceState?.getString("workspace_name")
        if (exportSession != null && name != null) exportFile = exportSession to name
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString("workspace_import", pickingSession)
        outState.putString("workspace_export", exportFile?.first)
        outState.putString("workspace_name", exportFile?.second)
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View =
        inflater.inflate(R.layout.fragment_conversation, container, false)

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        parentFragmentManager.setFragmentResultListener(HomeActivity.SHARE_RESULT, viewLifecycleOwner) { _, result ->
            val sharedText = result.getString("text").orEmpty()
            if (sharedText.isNotBlank()) {
                composer?.apply {
                    if (!text.isNullOrBlank()) append("\n")
                    append(sharedText)
                }
            }
            val streams = result.getParcelableArrayList<Uri>("streams").orEmpty()
            if (streams.isNotEmpty()) viewModel.attach(streams, fromShare = true)
        }
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                viewModel.approval.collectLatest { request ->
                    if (request == null) return@collectLatest
                    val dialog = MaterialAlertDialogBuilder(requireContext())
                        .setTitle(request.title)
                        .setMessage(request.summary)
                        .setNegativeButton("拒绝") { _, _ -> request.decision.complete(false) }
                        .setPositiveButton("仅允许本次") { _, _ -> request.decision.complete(true) }
                        .setOnCancelListener { request.decision.complete(false) }
                        .show()
                    try { awaitCancellation() } finally { dialog.dismiss() }
                }
            }
        }
        val recycler = view.findViewById<RecyclerView>(R.id.chatMessageList)
        list = recycler
        val rows = ConversationAdapter(::showUserMessageActions, ::showAttachmentPreview)
        adapter = rows
        recycler.layoutManager = LinearLayoutManager(requireContext()).apply { stackFromEnd = true }
        recycler.itemAnimator = null
        recycler.adapter = rows
        composer = view.findViewById(R.id.chatComposer)
        attachmentPreview = view.findViewById(R.id.chatAttachmentPreview)
        attachmentButton = view.findViewById(R.id.chatAttachmentButton)
        sendButton = view.findViewById(R.id.chatSendButton)
        emptyState = view.findViewById(R.id.chatEmptyState)

        view.findViewById<View>(R.id.chatHistoryButton).setOnClickListener { showHistory() }
        view.findViewById<View>(R.id.chatNewButton).setOnClickListener { viewModel.newConversation() }
        childFragmentManager.setFragmentResultListener(ServiceModelSheet.CHAT, viewLifecycleOwner) { _, data ->
            viewModel.selectModel(ServiceModelSheet.target(data), ServiceModelSheet.selection(data))
        }
        view.findViewById<View>(R.id.chatModelSelector).setOnClickListener {
            val session = viewModel.state.value.sessionId ?: return@setOnClickListener
            if (childFragmentManager.findFragmentByTag(ServiceModelSheet.CHAT) != null) return@setOnClickListener
            val choice = viewModel.currentModel(session)
            ServiceModelSheet.create(ServiceModelSheet.CHAT, session, choice.model, choice.pinned, chat = true)
                .showNow(childFragmentManager, ServiceModelSheet.CHAT)
        }
        view.findViewById<View>(R.id.chatJumpLatest).setOnClickListener {
            if (rows.itemCount > 0) recycler.smoothScrollToPosition(rows.itemCount - 1)
        }
        childFragmentManager.setFragmentResultListener(AttachmentSheet.REQUEST, viewLifecycleOwner) { _, data ->
            if (attachmentButton?.isEnabled != true) return@setFragmentResultListener
            when (data.getInt(AttachmentSheet.ACTION)) {
                R.id.attachFiles -> attachmentPicker.launch(arrayOf("*/*"))
                R.id.attachInput -> startActivity(Intent(requireContext(), ManualInputActivity::class.java))
                R.id.attachWorkspace -> showWorkspace()
            }
        }
        attachmentButton?.setOnClickListener {
            if (childFragmentManager.findFragmentByTag(AttachmentSheet.REQUEST) == null) {
                AttachmentSheet().showNow(childFragmentManager, AttachmentSheet.REQUEST)
            }
        }
        view.findViewById<TextView>(R.id.chatAttachmentPreview).setOnClickListener {
            showPendingAttachmentActions()
        }
        view.findViewById<View>(R.id.chatSendButton).setOnClickListener {
            if (viewModel.state.value.sending) {
                viewModel.cancelGeneration()
            } else {
                val message = composer?.text?.toString().orEmpty()
                if (viewModel.state.value.importing) return@setOnClickListener
                val reference = PATH_REFERENCE.find(message)
                if (reference != null) {
                    MaterialAlertDialogBuilder(requireContext())
                        .setTitle("通过系统选择器授权文件")
                        .setMessage("Notify 不会读取或上传设备路径。请手动选择要添加的文件，再点击发送。")
                        .setNegativeButton("取消", null)
                        .setPositiveButton("选择文件") { _, _ ->
                            composer?.setText(message.removeRange(reference.range))
                            attachmentPicker.launch(arrayOf("*/*"))
                        }.show()
                    return@setOnClickListener
                }
                val accepted = viewModel.send(message, attachments = pendingAttachments.toList())
                if (accepted) {
                    composer?.setText("")
                    renderAttachmentPreview()
                } else if (viewModel.state.value.recoverableRun != null) {
                    Toast.makeText(requireContext(), "请先核对已中断操作，再继续对话", Toast.LENGTH_LONG).show()
                }
            }
        }
        composer?.setOnEditorActionListener { _, actionId, event ->
            val send = actionId == EditorInfo.IME_ACTION_SEND ||
                (event?.keyCode == KeyEvent.KEYCODE_ENTER && event.isShiftPressed.not())
            if (send && !viewModel.state.value.sending) {
                view.findViewById<View>(R.id.chatSendButton).performClick()
                true
            } else false
        }
        composer?.doAfterTextChanged {
            val state = viewModel.state.value
            updateSendButton(state.sending, state.loading)
        }

        viewLifecycleOwner.lifecycleScope.launch {
            var previousSession: String? = null
            var lastReportedError: String? = null
            var lastRecoveryRunId: String? = null
            viewModel.state.collect { state ->
                val wasNearBottom = recycler.adapter?.itemCount == 0 ||
                    (recycler.layoutManager as? LinearLayoutManager)?.findLastVisibleItemPosition()?.let {
                        it >= (rows.itemCount - 2).coerceAtLeast(0)
                    } == true
                if (previousSession != null && previousSession != state.sessionId) composer?.setText("")
                previousSession = state.sessionId
                renderAttachmentPreview()
                rows.submitList(state.messages)
                emptyState?.visibility = if (state.messages.isEmpty()) View.VISIBLE else View.GONE
                view.findViewById<TextView>(R.id.chatSessionTitle).text = state.sessions
                    .firstOrNull { it.id == state.sessionId }?.title ?: "新对话"
                val modelLabel = state.modelName.ifBlank { getString(R.string.chat_service_pick) }
                view.findViewById<com.google.android.material.button.MaterialButton>(R.id.chatModelSelector).text = modelLabel
                updateSendButton(state.sending, state.loading)
                if (state.error == null) {
                    lastReportedError = null
                } else if (state.error != lastReportedError) {
                    lastReportedError = state.error
                    Toast.makeText(requireContext(), state.error, Toast.LENGTH_LONG).show()
                }
                val interrupted = state.recoverableRun
                if (interrupted == null) {
                    lastRecoveryRunId = null
                } else if (lastRecoveryRunId != interrupted.id) {
                    lastRecoveryRunId = interrupted.id
                    MaterialAlertDialogBuilder(requireContext())
                        .setTitle("上次对话未完成")
                        .setMessage("上次运行中断，某项操作可能已提交。Notify 不会自动重放工具调用。请核对上方对话和实际事项。继续会解除发送限制，放弃会清理这次运行记录。")
                        .setNegativeButton("稍后") { _, _ -> }
                        .setPositiveButton("我已核对，继续对话") { _, _ ->
                            viewModel.acknowledgeInterruptedRun(interrupted.id)
                        }
                        .setNeutralButton("放弃并清理记录") { _, _ ->
                            viewModel.discardInterruptedRun(interrupted.id)
                        }
                        .setOnCancelListener { }
                        .show()
                }
                if (wasNearBottom && rows.itemCount > 0) recycler.post { recycler.scrollToPosition(rows.itemCount - 1) }
            }
        }
        renderAttachmentPreview()
    }

    override fun onResume() {
        super.onResume()
        viewModel.refreshModelName()
    }

    private fun updateSendButton(sending: Boolean, loading: Boolean = viewModel.state.value.loading) {
        sendButton?.apply {
            setIconResource(if (sending) R.drawable.ic_stop else R.drawable.ic_send)
            contentDescription = if (sending) "停止生成" else "发送"
            isEnabled = !loading && !viewModel.state.value.importing
        }
        composer?.isEnabled = !sending
        attachmentButton?.isEnabled = !sending && !viewModel.state.value.importing
        attachmentPreview?.isEnabled = !sending && !viewModel.state.value.importing
    }

    private fun showHistory() {
        val sessions = viewModel.state.value.sessions
        if (sessions.isEmpty()) return
        val current = viewModel.state.value.sessionId
        val dialog = MaterialAlertDialogBuilder(requireContext())
            .setTitle("对话历史")
            .setItems(sessions.map { if (it.id == current) "✓  ${it.title}" else it.title }.toTypedArray()) { _, which ->
                viewModel.selectConversation(sessions[which].id)
            }
            .setNeutralButton("清空全部") { _, _ ->
                MaterialAlertDialogBuilder(requireContext())
                    .setTitle("清空全部对话？")
                    .setMessage("将永久删除 ${sessions.size} 个对话、消息和对应工作区文件，此操作无法撤销。")
                    .setNegativeButton("取消", null)
                    .setPositiveButton("清空") { _, _ -> viewModel.clearHistory() }
                    .show()
            }
            .setNegativeButton("关闭", null)
            .create()
        dialog.show()
        dialog.listView.setOnItemLongClickListener { _, _, which, _ ->
            val selected = sessions[which]
            dialog.dismiss()
            MaterialAlertDialogBuilder(requireContext())
                .setTitle("删除此对话？")
                .setMessage("“${selected.title}”及其全部消息和工作区文件将被永久删除。")
                .setNegativeButton("取消", null)
                .setPositiveButton("删除") { _, _ -> viewModel.deleteConversation(selected.id) }
                .show()
            true
        }
    }

    private fun showWorkspace() {
        val id = viewModel.state.value.sessionId ?: return
        if (!ChatToolPolicy(requireContext()).enabled(ChatCapability.FILES)) {
            Toast.makeText(requireContext(), "请在工具 → AI 对话工具权限中启用工作区", Toast.LENGTH_LONG).show()
            return
        }
        viewLifecycleOwner.lifecycleScope.launch {
            val names = withContext(Dispatchers.IO) { viewModel.workspace(id).files().map { it.name } }
            val options = listOf("导入文件副本（最多 8 MiB）") + names.map { "导出 · $it" }
            MaterialAlertDialogBuilder(requireContext()).setTitle("本对话工作区")
                .setItems(options.toTypedArray()) { _, i ->
                    if (i == 0) {
                        pickingSession = id
                        workspacePicker.launch(arrayOf("*/*"))
                    } else {
                        val name = names[i - 1]
                        exportFile = id to name
                        exportPicker.launch(name)
                    }
                }.setNegativeButton("关闭", null).show()
        }
    }

    private fun transferFile(uri: Uri, id: String, export: String?) {
        if (id != viewModel.state.value.sessionId || viewModel.state.value.sending) return
        val resolver = requireContext().contentResolver
        viewLifecycleOwner.lifecycleScope.launch {
            val status = try {
                withContext(Dispatchers.IO) {
                    val workspace = viewModel.workspace(id)
                    if (export == null) {
                        val name = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                            .use { cursor ->
                                val index = cursor?.getColumnIndex(OpenableColumns.DISPLAY_NAME) ?: -1
                                if (index >= 0 && cursor?.moveToFirst() == true) cursor.getString(index) else null
                            } ?: error("Missing file name")
                        requireNotNull(resolver.openInputStream(uri)).use { workspace.save(name, it) }
                        "已导入 $name，可在本对话中指定该文件"
                    } else {
                        workspace.open(export).use { input ->
                            requireNotNull(resolver.openOutputStream(uri, "wt")).use { input.copyTo(it) }
                        }
                        "已导出 $export"
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                "文件操作失败，请检查名称、同名文件、大小及读写权限"
            }
            Toast.makeText(requireContext(), status, Toast.LENGTH_LONG).show()
        }
    }

    private fun renderAttachmentPreview() {
        attachmentPreview?.apply {
            val importing = viewModel.state.value.importing
            text = if (importing) "正在准备附件，尚未上传…" else if (pendingAttachments.isEmpty()) "" else {
                val names = pendingAttachments.take(3).joinToString("、") { it.name }
                "📎 ${pendingAttachments.size} 个附件 · $names${if (pendingAttachments.size > 3) " 等" else ""} · 发送至 ${viewModel.state.value.modelName.ifBlank { "当前主模型" }} · 点击管理"
            }
            visibility = if (!importing && pendingAttachments.isEmpty()) View.GONE else View.VISIBLE
        }
        val state = viewModel.state.value
        updateSendButton(state.sending, state.loading)
    }

    private fun showAttachmentPreview(message: com.example.qqaihelper.data.ConversationMessage) {
        val content = TextView(requireContext()).apply {
            text = buildString {
                if (!message.attachmentName.isNullOrBlank()) {
                    append(message.attachmentName)
                    append("\n")
                    append(message.attachmentContent.orEmpty())
                }
                message.attachments.forEach { attachment ->
                    if (isNotEmpty()) append("\n\n")
                    append(attachment.name)
                    append("\n")
                    append(attachment.mimeType)
                    append(" · ")
                    append(attachment.size)
                    append(" bytes")
                }
            }
            setTextIsSelectable(true)
            setPadding(20, 12, 20, 12)
        }
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(message.attachmentName ?: message.attachments.firstOrNull()?.name ?: "附件")
            .setView(android.widget.ScrollView(requireContext()).apply { addView(content) })
            .setPositiveButton("关闭", null)
            .show()
    }

    private fun showPendingAttachmentActions() {
        if (pendingAttachments.isEmpty()) return
        MaterialAlertDialogBuilder(requireContext())
            .setTitle("发送前管理附件")
            .setItems(pendingAttachments.map { "移除 · ${it.name}" }.toTypedArray()) { _, index ->
                pendingAttachments.getOrNull(index)?.let { attachment ->
                    viewModel.removePending(attachment.id)
                }
            }
            .setPositiveButton("全部移除") { _, _ ->
                viewModel.removePending(null)
            }
            .setNegativeButton("关闭", null)
            .show()
    }

    private fun showUserMessageActions(message: ConversationMessage) {
        val state = viewModel.state.value
        if (state.sending || state.loading || state.importing) return
        if (state.recoverableRun != null) {
            Toast.makeText(requireContext(), R.string.chat_action_review_first, Toast.LENGTH_LONG).show()
            return
        }
        val answerOnly = state.messages.any { it.id >= message.id && ConversationStore.needsAnswerOnlyEdit(it) }
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.chat_action_user_message)
            .setItems(arrayOf(getString(R.string.chat_action_edit), getString(R.string.chat_action_retract))) { _, which ->
                if (which == 0) {
                    showMessageEditor(requireContext(), message, answerOnly) { edited ->
                        viewModel.editAndResend(message.id, edited)
                    }
                } else {
                    showMessageRetraction(requireContext()) { viewModel.retract(message.id) }
                }
            }
            .show()
    }

    private companion object {
        val PATH_REFERENCE = Regex("""@(?:/|file://|content://|[A-Za-z]:[\\/])\S+""")
    }
}

internal fun showMessageRetraction(context: Context, onConfirm: () -> Unit): AlertDialog =
    MaterialAlertDialogBuilder(context)
        .setTitle(R.string.chat_action_retract_title)
        .setMessage(context.getString(R.string.chat_action_retract_warning) + "\n\n" +
            context.getString(R.string.chat_action_effects_remain))
        .setNegativeButton(android.R.string.cancel, null)
        .setPositiveButton(R.string.chat_action_retract) { _, _ -> onConfirm() }
        .show()

internal fun showMessageEditor(
    context: Context,
    message: ConversationMessage,
    answerOnly: Boolean,
    onConfirm: (String) -> Unit,
): AlertDialog {
    val input = EditText(context).apply {
        id = android.R.id.input
        setText(message.content)
        setSelection(text.length)
        minLines = 3
        maxLines = 8
    }
    val dialog = MaterialAlertDialogBuilder(context)
        .setTitle(R.string.chat_action_edit)
        .setView(input)
        .setNegativeButton(android.R.string.cancel, null)
        .setPositiveButton(R.string.chat_action_review_edit) { _, _ ->
            val warning = buildList {
                add(context.getString(R.string.chat_action_edit_warning))
                add(context.getString(R.string.chat_action_effects_remain))
                if (message.attachmentName != null || message.attachments.isNotEmpty()) {
                    add(context.getString(R.string.chat_action_resend_attachments))
                }
                add(context.getString(if (answerOnly) R.string.chat_action_answer_only else R.string.chat_action_tools_allowed))
            }.joinToString("\n\n")
            MaterialAlertDialogBuilder(context)
                .setTitle(R.string.chat_action_confirm_title)
                .setMessage(warning)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(if (answerOnly) R.string.chat_action_reply else R.string.chat_action_resend) { _, _ ->
                    onConfirm(input.text.toString().trim())
                }
                .show()
        }
        .show()
    val review = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
    review.isEnabled = !input.text.isNullOrBlank()
    input.doAfterTextChanged { review.isEnabled = !it.isNullOrBlank() }
    return dialog
}
