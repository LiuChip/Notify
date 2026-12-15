package com.example.qqaihelper.ui

import android.content.Intent
import android.database.Cursor
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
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
import com.example.qqaihelper.ModelEndpointActivity
import com.example.qqaihelper.R
import com.example.qqaihelper.data.ConversationStore
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.textfield.TextInputEditText
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Four-tab AI conversation surface with history, streaming, editable turns and explicit attachments. */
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

    private var pendingAttachment: ConversationViewModel.ConversationAttachment? = null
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

    private val textFilePicker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) readTextAttachment(uri)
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
        view.findViewById<View>(R.id.chatModelSelector).setOnClickListener {
            startActivity(Intent(requireContext(), ModelEndpointActivity::class.java))
        }
        view.findViewById<View>(R.id.chatJumpLatest).setOnClickListener {
            if (rows.itemCount > 0) recycler.smoothScrollToPosition(rows.itemCount - 1)
        }
        attachmentButton?.setOnClickListener { showAttachmentActions() }
        view.findViewById<TextView>(R.id.chatAttachmentPreview).setOnClickListener {
            pendingAttachment = null
            renderAttachmentPreview()
        }
        view.findViewById<View>(R.id.chatSendButton).setOnClickListener {
            if (viewModel.state.value.sending) {
                viewModel.cancelGeneration()
            } else {
                val message = composer?.text?.toString().orEmpty()
                val accepted = viewModel.send(message, pendingAttachment)
                if (accepted) {
                    composer?.setText("")
                    pendingAttachment = null
                    renderAttachmentPreview()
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
            var lastReportedError: String? = null
            viewModel.state.collect { state ->
                val wasNearBottom = recycler.adapter?.itemCount == 0 ||
                    (recycler.layoutManager as? LinearLayoutManager)?.findLastVisibleItemPosition()?.let {
                        it >= (rows.itemCount - 2).coerceAtLeast(0)
                    } == true
                rows.submitList(state.messages)
                emptyState?.visibility = if (state.messages.isEmpty()) View.VISIBLE else View.GONE
                view.findViewById<TextView>(R.id.chatSessionTitle).text = state.sessions
                    .firstOrNull { it.id == state.sessionId }?.title ?: "新对话"
                val modelLabel = state.modelName.ifBlank { "选择模型" }
                view.findViewById<com.google.android.material.button.MaterialButton>(R.id.chatModelSelector).text = modelLabel
                updateSendButton(state.sending, state.loading)
                if (state.error == null) {
                    lastReportedError = null
                } else if (state.error != lastReportedError) {
                    lastReportedError = state.error
                    Toast.makeText(requireContext(), "模型请求未完成，请检查模型设置与网络。", Toast.LENGTH_LONG).show()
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
            isEnabled = !loading
        }
        composer?.isEnabled = !sending
        attachmentButton?.isEnabled = !sending
        attachmentPreview?.isEnabled = !sending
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

    private fun showAttachmentActions() {
        MaterialAlertDialogBuilder(requireContext())
            .setTitle("添加内容")
            .setItems(arrayOf("读取文字文件", "语音、图片或文档录入", "对话工作区 · 导入或导出文件")) { _, which ->
                if (which == 0) textFilePicker.launch(arrayOf("text/*", "application/json", "application/xml", "application/yaml"))
                else if (which == 1) startActivity(Intent(requireContext(), ManualInputActivity::class.java))
                else showWorkspace()
            }
            .show()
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
                            .use(::displayName) ?: error("Missing file name")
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

    private fun readTextAttachment(uri: Uri) {
        viewLifecycleOwner.lifecycleScope.launch {
            try {
                val attachment = withContext(Dispatchers.IO) { readAttachment(uri) }
                pendingAttachment = attachment
                renderAttachmentPreview()
            } catch (failure: Exception) {
                Toast.makeText(requireContext(), failure.message ?: "无法读取该文字文件", Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun readAttachment(uri: Uri): ConversationViewModel.ConversationAttachment {
        val resolver = requireContext().contentResolver
        val name = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            .use(::displayName) ?: "附件.txt"
        val extension = name.substringAfterLast('.', "").lowercase()
        if (extension !in TEXT_EXTENSIONS) throw IllegalArgumentException("目前只支持常见文字文件（TXT、MD、CSV、JSON 等）")
        val input = resolver.openInputStream(uri) ?: throw IllegalArgumentException("无法打开文件")
        val bytes = input.use { stream ->
            val output = ByteArrayOutputStream()
            val buffer = ByteArray(8 * 1024)
            while (true) {
                val read = stream.read(buffer)
                if (read < 0) break
                if (output.size() + read > MAX_ATTACHMENT_BYTES) throw IllegalArgumentException("文字文件不能超过 512 KiB")
                output.write(buffer, 0, read)
            }
            output.toByteArray()
        }
        val content = bytes.toString(Charsets.UTF_8).removePrefix("\uFEFF")
        if (content.isBlank()) throw IllegalArgumentException("该文件没有可读取的文字")
        if ('\u0000' in content) throw IllegalArgumentException("该文件看起来不是文字文件")
        return ConversationViewModel.ConversationAttachment(name, content)
    }

    private fun displayName(cursor: Cursor?): String? = cursor?.let {
        if (!it.moveToFirst()) return@let null
        val index = it.getColumnIndex(OpenableColumns.DISPLAY_NAME)
        if (index < 0) null else it.getString(index)
    }

    private fun renderAttachmentPreview() {
        attachmentPreview?.apply {
            val name = pendingAttachment?.name
            text = name?.let { "📎 $it   ·   点击移除" }.orEmpty()
            visibility = if (name == null) View.GONE else View.VISIBLE
        }
        val state = viewModel.state.value
        updateSendButton(state.sending, state.loading)
    }

    private fun showAttachmentPreview(message: com.example.qqaihelper.data.ConversationMessage) {
        val content = TextView(requireContext()).apply {
            text = message.attachmentContent.orEmpty()
            setTextIsSelectable(true)
            setPadding(20, 12, 20, 12)
        }
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(message.attachmentName ?: "附件")
            .setView(android.widget.ScrollView(requireContext()).apply { addView(content) })
            .setPositiveButton("关闭", null)
            .show()
    }

    private fun showUserMessageActions(message: com.example.qqaihelper.data.ConversationMessage) {
        if (viewModel.state.value.sending) return
        MaterialAlertDialogBuilder(requireContext())
            .setTitle("你的消息")
            .setItems(arrayOf("编辑并重新生成", "撤回此消息及其后的对话")) { _, which ->
                if (which == 0) promptEdit(message.content, message.id)
                else MaterialAlertDialogBuilder(requireContext())
                    .setMessage("撤回后，会一并移除此消息之后依赖它的对话记录。")
                    .setNegativeButton("取消", null)
                    .setPositiveButton("撤回") { _, _ -> viewModel.retract(message.id) }
                    .show()
            }
            .show()
    }

    private fun promptEdit(original: String, messageId: Long) {
        val input = EditText(requireContext()).apply {
            setText(original)
            setSelection(text.length)
            minLines = 3
            maxLines = 8
        }
        MaterialAlertDialogBuilder(requireContext())
            .setTitle("编辑消息")
            .setView(input)
            .setNegativeButton("取消", null)
            .setPositiveButton("保存并重新生成") { _, _ -> viewModel.editAndResend(messageId, input.text.toString()) }
            .show()
    }

    companion object {
        private const val MAX_ATTACHMENT_BYTES = 512 * 1024
        private val TEXT_EXTENSIONS = setOf(
            "txt", "md", "markdown", "csv", "tsv", "json", "xml", "html", "htm", "yaml", "yml", "log",
            "kt", "java", "py", "js", "ts", "sh", "sql", "properties", "ini", "conf", "toml",
        )
    }
}
