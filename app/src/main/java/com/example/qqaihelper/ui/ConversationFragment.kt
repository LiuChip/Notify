package com.example.qqaihelper.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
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
import androidx.core.view.doOnNextLayout
import androidx.core.widget.doAfterTextChanged
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.example.qqaihelper.HomeActivity
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import com.example.qqaihelper.R
import com.example.qqaihelper.data.ConversationMessage
import com.example.qqaihelper.data.ConversationStore
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.textfield.TextInputEditText
import kotlinx.coroutines.launch

/** AI conversation surface with history, streaming, editable turns and explicit attachments. */
class ConversationFragment : Fragment() {
    private val viewModel by lazy { ChatRuntime.viewModel(requireActivity()) }
    private val drafts by lazy { ConversationDrafts(requireContext()) }
    private val composerState by lazy { ViewModelProvider(requireActivity())[ConversationComposerState::class.java] }
    private var draftSession: String? = null
    private var draftRevision = 0L
    private var timeline: ChatTimeline? = null
    private var attachmentSession: String? = null
    private var pathReference: String? = null

    private val pendingAttachments get() = viewModel.state.value.pendingFiles
    private var adapter: ConversationAdapter? = null
    private var list: RecyclerView? = null
    private var composer: TextInputEditText? = null
    private var attachmentPreview: TextView? = null
    private var attachmentButton: com.google.android.material.button.MaterialButton? = null
    private var sendButton: com.google.android.material.button.MaterialButton? = null
    private var emptyState: View? = null

    private val attachmentPicker = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        val expected = attachmentSession
        val path = pathReference
        attachmentSession = null
        pathReference = null
        if (uris.isEmpty() || expected == null) return@registerForActivityResult
        val current = viewModel.state.value.sessionId
        if (current != null && expected != current) {
            Toast.makeText(requireContext(), R.string.chat_picker_session_changed, Toast.LENGTH_LONG).show()
            return@registerForActivityResult
        }
        val before = pendingAttachments.map { it.id }.toSet()
        viewModel.attach(uris, expectedSession = expected)
        // Keep a path reference intact when the picker or the import fails.
        if (path != null) viewLifecycleOwner.lifecycleScope.launch {
            val result = viewModel.state.first { !it.loading && !it.importing }
            if (draftSession != expected || expected != result.sessionId || result.pendingFiles.none { it.id !in before }) {
                return@launch
            }
            val match = PATH_REFERENCE.find(composer?.text?.toString().orEmpty())
            if (match?.value == path) composer?.text?.delete(match.range.first, match.range.last + 1)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        attachmentSession = savedInstanceState?.getString("attachment_session")
        pathReference = savedInstanceState?.getString("attachment_path")
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString("attachment_session", attachmentSession)
        outState.putString("attachment_path", pathReference)
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View =
        inflater.inflate(R.layout.fragment_conversation, container, false)

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        bindOrganizer(view)
        parentFragmentManager.setFragmentResultListener(HomeActivity.SHARE_RESULT, viewLifecycleOwner) { _, result ->
            val session = viewModel.state.value.sessionId
            bindDraft(session)
            val sharedText = result.getString("text").orEmpty()
            if (sharedText.isNotBlank()) {
                composer?.apply {
                    if (!text.isNullOrBlank()) append("\n")
                    append(sharedText)
                }
            }
            val streams = result.getParcelableArrayList<Uri>("streams").orEmpty()
            if (streams.isNotEmpty()) viewModel.attach(streams, fromShare = true, expectedSession = session)
        }
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                viewModel.approval.collectLatest { request ->
                    if (request == null) return@collectLatest
                    val dialog = request.review?.let { review ->
                        showScheduleReview(review) { request.decision.complete(it) }
                    } ?: MaterialAlertDialogBuilder(requireContext())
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
        timeline = ChatTimeline(recycler, rows, view.findViewById(R.id.chatJumpLatest), composerState)
        composer = view.findViewById<TextInputEditText>(R.id.chatComposer).apply {
            // The default EditText restore knows nothing about which session owns the text.
            isSaveEnabled = false
            setText(composerState.waiting)
            setSelection(text?.length ?: 0)
        }
        bindDraft(viewModel.state.value.sessionId)
        attachmentPreview = view.findViewById(R.id.chatAttachmentPreview)
        attachmentButton = view.findViewById(R.id.chatAttachmentButton)
        sendButton = view.findViewById(R.id.chatSendButton)
        emptyState = view.findViewById(R.id.chatEmptyState)

        view.findViewById<View>(R.id.chatHistoryButton).setOnClickListener { showHistory() }
        val title = view.findViewById<TextView>(R.id.chatSessionTitle)
        val rename = view.findViewById<View>(R.id.chatRenameButton)
        rename.setOnClickListener {
            val state = viewModel.state.value
            val session = state.sessions.firstOrNull { it.id == state.sessionId } ?: return@setOnClickListener
            if (childFragmentManager.findFragmentByTag(RenameChatDialog.TAG) == null) {
                RenameChatDialog.create(session.id, session.displayTitle(getString(R.string.chat_default_title)))
                    .showNow(childFragmentManager, RenameChatDialog.TAG)
            }
        }
        val newChat = view.findViewById<View>(R.id.chatNewButton)
        newChat.setOnClickListener { viewModel.newConversation() }
        childFragmentManager.setFragmentResultListener(ServiceModelSheet.CHAT, viewLifecycleOwner) { _, data ->
            viewModel.selectModel(ServiceModelSheet.target(data), ServiceModelSheet.selection(data))
        }
        val modelSelector = view.findViewById<com.google.android.material.button.MaterialButton>(R.id.chatModelSelector)
        modelSelector.setOnClickListener {
            val session = viewModel.state.value.sessionId ?: return@setOnClickListener
            if (childFragmentManager.findFragmentByTag(ServiceModelSheet.CHAT) != null) return@setOnClickListener
            val choice = viewModel.currentModel(session)
            ServiceModelSheet.create(ServiceModelSheet.CHAT, session, choice.model, choice.pinned, chat = true)
                .showNow(childFragmentManager, ServiceModelSheet.CHAT)
        }
        childFragmentManager.setFragmentResultListener(AttachmentSheet.REQUEST, viewLifecycleOwner) { _, data ->
            if (attachmentButton?.isEnabled != true) return@setFragmentResultListener
            when (data.getInt(AttachmentSheet.ACTION)) {
                R.id.attachFiles -> pickAttachment()
                R.id.attachInput -> startActivity(Intent(requireContext(), ManualInputActivity::class.java))
                R.id.attachWorkspace -> showWorkspace()
                R.id.attachOrganize -> OrganizeDialogFragment.show(childFragmentManager, viewModel.state.value.sessionId)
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
                val session = draftSession ?: return@setOnClickListener
                if (viewModel.state.value.importing || session != viewModel.state.value.sessionId) return@setOnClickListener
                val message = composer?.text?.toString().orEmpty()
                val reference = PATH_REFERENCE.find(message)
                if (reference != null) {
                    MaterialAlertDialogBuilder(requireContext())
                        .setTitle("通过系统选择器授权文件")
                        .setMessage("Notify 不会读取或上传设备路径。请手动选择要添加的文件，再点击发送。")
                        .setNegativeButton("取消", null)
                        .setPositiveButton("选择文件") { _, _ ->
                            if (draftSession == session) pickAttachment(reference.value)
                        }.show()
                    return@setOnClickListener
                }
                val accepted = viewModel.send(message, attachments = pendingAttachments.toList())
                if (!accepted && viewModel.state.value.recoverableRun != null) {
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
        composer?.doAfterTextChanged { value ->
            val session = draftSession
            val text = value?.toString().orEmpty()
            if (session == null) composerState.waiting = text else drafts.save(session, text)
            val state = viewModel.state.value
            updateSendButton(state.sending, state.loading)
        }

        viewLifecycleOwner.lifecycleScope.launch {
            var lastReportedError: String? = null
            var lastRecoveryRunId: String? = null
            viewModel.state.collect { state ->
                bindDraft(state.sessionId)
                newChat.isEnabled = !state.sending && !state.loading && !state.importing
                val session = state.sessions.firstOrNull { it.id == state.sessionId }
                rename.isEnabled = newChat.isEnabled && session != null
                val defaultTitle = getString(R.string.chat_default_title)
                title.text = session?.displayTitle(defaultTitle) ?: defaultTitle
                renderAttachmentPreview()
                timeline?.submit(state.sessionId, state.messages)
                emptyState?.visibility = if (state.messages.isEmpty()) View.VISIBLE else View.GONE
                val modelLabel = state.modelName.ifBlank { getString(R.string.chat_service_pick) }
                if (modelSelector.text != modelLabel) modelSelector.text = modelLabel
                if (modelSelector.tooltipText != modelLabel) modelSelector.tooltipText = modelLabel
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
            }
        }
        renderAttachmentPreview()
    }

    private fun bindDraft(session: String?) {
        val revision = viewModel.state.value.draftRevision
        if (session == null || (draftSession == session && draftRevision == revision)) return
        val field = composer ?: return
        draftSession = session
        draftRevision = revision
        val text = composerState.takeDraft(session, drafts)
        if (field.text?.toString() != text) {
            field.setText(text)
            field.setSelection(text.length)
        }
    }

    private fun pickAttachment(reference: String? = null) {
        val session = draftSession ?: return
        if (session != viewModel.state.value.sessionId || attachmentButton?.isEnabled != true) return
        attachmentSession = session
        pathReference = reference
        attachmentPicker.launch(arrayOf("*/*"))
    }

    override fun onDestroyView() {
        timeline?.remember()
        timeline = null
        list?.adapter = null
        list = null
        adapter = null
        draftSession = null
        composer = null
        attachmentButton = null
        sendButton = null
        emptyState = null
        attachmentPreview = null
        super.onDestroyView()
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
        attachmentButton?.isEnabled = !loading && !sending && !viewModel.state.value.importing
        attachmentPreview?.isEnabled = !sending && !viewModel.state.value.importing
    }

    private fun showHistory() {
        if (childFragmentManager.findFragmentByTag("conversation_history") == null) {
            ConversationHistorySheet().show(childFragmentManager, "conversation_history")
        }
    }

    private fun showWorkspace() {
        val id = viewModel.state.value.sessionId ?: return
        WorkspaceDialog.create(id).show(childFragmentManager, "chat-workspace")
    }

    private fun renderAttachmentPreview() {
        attachmentPreview?.apply {
            val state = viewModel.state.value
            val limited = state.sending && state.backgroundLimited
            text = if (limited) getString(R.string.chat_background_limited)
            else if (state.importing) "正在准备附件，尚未上传…" else if (pendingAttachments.isEmpty()) "" else {
                val names = pendingAttachments.take(3).joinToString("、") { it.name }
                "📎 ${pendingAttachments.size} 个附件 · $names${if (pendingAttachments.size > 3) " 等" else ""} · 发送至 ${viewModel.state.value.modelName.ifBlank { "当前主模型" }} · 点击管理"
            }
            accessibilityLiveRegion = if (limited) View.ACCESSIBILITY_LIVE_REGION_POLITE else View.ACCESSIBILITY_LIVE_REGION_NONE
            visibility = if (text.isNullOrEmpty()) View.GONE else View.VISIBLE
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
        val session = draftSession ?: return
        val files = pendingAttachments.toList()
        if (files.isEmpty() || session != viewModel.state.value.sessionId) return
        MaterialAlertDialogBuilder(requireContext())
            .setTitle("发送前管理附件")
            .setItems(files.map { "移除 · ${it.name}" }.toTypedArray()) { _, index ->
                if (session == viewModel.state.value.sessionId) viewModel.removePending(files[index].id)
            }
            .setPositiveButton("全部移除") { _, _ ->
                if (session == viewModel.state.value.sessionId && files == pendingAttachments) viewModel.removePending(null)
            }
            .setNegativeButton("关闭", null)
            .show()
    }

    private fun showUserMessageActions(message: ConversationMessage) {
        val state = viewModel.state.value
        if (message.sessionId != state.sessionId || state.sending || state.loading || state.importing) return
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
                        if (viewModel.state.value.sessionId == message.sessionId) viewModel.editAndResend(message.id, edited)
                    }
                } else {
                    showMessageRetraction(requireContext()) {
                        if (viewModel.state.value.sessionId == message.sessionId) viewModel.retract(message.id)
                    }
                }
            }
            .show()
    }

    private companion object {
        val PATH_REFERENCE = Regex("""@(?:/|file://|content://|[A-Za-z]:[\\/])\S+""")
    }
}

/** Never pull a reader down to the latest token just because the last bubble is partly visible. */
private class ChatTimeline(
    private val list: RecyclerView,
    private val rows: ConversationAdapter,
    private val jump: View,
    private val state: ConversationComposerState,
) : RecyclerView.OnScrollListener() {
    private var session: String? = null
    private var following = true
    private var shown: List<ConversationMessage>? = null
    private val manager get() = list.layoutManager as LinearLayoutManager

    init {
        list.isSaveEnabled = false
        list.addOnScrollListener(this)
        jump.setOnClickListener { latest() }
    }

    fun remember() {
        val id = session ?: return
        if (!list.canScrollVertically(1)) state.readingPositions.remove(id)
        else manager.onSaveInstanceState()?.let { state.readingPositions[id] = it }
    }

    fun submit(id: String?, messages: List<ConversationMessage>) {
        if (id == null) return
        val changed = id != session
        if (!changed && shown === messages) return
        shown = messages
        if (changed) {
            remember()
            list.stopScroll()
            session = id
        }
        val anchor = if (changed) state.readingPositions.remove(id) else null
        val atBottom = following && list.scrollState == RecyclerView.SCROLL_STATE_IDLE && !list.canScrollVertically(1)
        val first = manager.findFirstVisibleItemPosition()
        val top = if (!changed && !atBottom && list.scrollState == RecyclerView.SCROLL_STATE_IDLE &&
            first in messages.indices && first < rows.itemCount && rows.getItemId(first) == messages[first].id
        ) manager.findViewByPosition(first)?.top else null
        rows.submitList(messages)
        if (anchor != null) {
            following = false
            manager.onRestoreInstanceState(anchor)
        } else if (changed || atBottom) {
            latest()
        } else if (top != null) {
            // A single streaming bubble can be taller than the viewport. Anchor its top
            // so changes in the bubble's height do not move the text being read.
            manager.scrollToPositionWithOffset(first, top - list.paddingTop)
        }
        updateJump()
    }

    private fun latest() {
        following = true
        if (rows.itemCount == 0) return
        val target = rows.itemCount - 1
        val expected = session
        list.doOnNextLayout {
            list.post {
                if (expected != session || target != rows.itemCount - 1 || !following ||
                    list.adapter !== rows || list.scrollState != RecyclerView.SCROLL_STATE_IDLE) return@post
                val bottom = manager.findViewByPosition(target)?.bottom ?: return@post
                val distance = bottom + list.paddingBottom - list.height
                if (distance > 0) list.scrollBy(0, distance)
                updateJump()
            }
        }
        manager.scrollToPosition(target)
    }

    override fun onScrollStateChanged(recyclerView: RecyclerView, newState: Int) {
        if (newState == RecyclerView.SCROLL_STATE_DRAGGING) following = false
        if (newState == RecyclerView.SCROLL_STATE_IDLE) following = !list.canScrollVertically(1)
        updateJump()
    }

    override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
        if (dy != 0) following = !list.canScrollVertically(1)
        updateJump()
    }

    private fun updateJump() {
        jump.visibility = if (list.canScrollVertically(1)) View.VISIBLE else View.GONE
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
