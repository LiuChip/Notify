package com.example.qqaihelper.ui

import android.app.Application
import android.app.Dialog
import android.content.ActivityNotFoundException
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.text.format.Formatter
import android.view.View
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.os.bundleOf
import androidx.fragment.app.DialogFragment
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.qqaihelper.R
import com.example.qqaihelper.agent.ChatCapability
import com.example.qqaihelper.agent.ChatToolPolicy
import com.example.qqaihelper.agent.ChatWorkspace
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The picker, retry and permission editor all stay tied to the original chat. */
class WorkspaceDialog : DialogFragment() {
    private val session get() = requireNotNull(requireArguments().getString(SESSION))
    private val files by lazy { ViewModelProvider(this)[WorkspaceFiles::class.java] }
    private var exporting: String? = null
    private val importFile = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null && available()) files.load(session, WorkspaceFiles.Transfer(uri, null))
    }
    private val exportFile = registerForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        val name = exporting
        exporting = null
        if (uri != null && name != null && available()) files.load(session, WorkspaceFiles.Transfer(uri, name))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        exporting = savedInstanceState?.getString(EXPORT)
        childFragmentManager.setFragmentResultListener(ToolsPermissionsDialog.SAVED, this) { _, _ ->
            files.load(session)
        }
        files.state.observe(this) { state -> (dialog as? ToolsPage)?.let { render(it, state) } }
    }

    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog =
        ToolsPage(requireContext(), getString(R.string.ws_title))

    override fun onStart() {
        super.onStart()
        if (files.state.value == null || files.state.value?.allowed != allowed()) files.load(session)
        files.state.value?.let { render(requireDialog() as ToolsPage, it) }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(EXPORT, exporting)
    }

    private fun allowed() = ChatToolPolicy(requireContext()).enabled(ChatCapability.FILES)

    private fun available(): Boolean {
        val chat = ChatRuntime.viewModel(requireActivity()).state.value
        if (chat.sessionId != session || chat.sending) {
            val message = if (chat.sessionId != session) R.string.chat_picker_session_changed else R.string.ws_busy
            Toast.makeText(requireContext(), message, Toast.LENGTH_LONG).show()
            return false
        }
        if (!allowed()) files.load(session)
        return allowed()
    }

    private fun pick(block: () -> Unit) {
        if (!available()) return
        try { block() } catch (_: ActivityNotFoundException) {
            Toast.makeText(requireContext(), R.string.ws_picker, Toast.LENGTH_LONG).show()
        }
    }

    private fun render(page: ToolsPage, state: WorkspaceFiles.State) {
        page.body.removeAllViews()
        if (!state.allowed) {
            page.label(page.card(), getString(R.string.ws_limited))
            page.action(R.string.ws_grant, primary = true) {
                ToolsPermissionsDialog().show(childFragmentManager, "workspace-permissions")
            }.id = R.id.workspaceGrant
            return
        }
        val card = page.card()
        page.label(card, getString(R.string.ws_info), note = true)
        if (state.status != null) {
            page.label(card, getString(state.status, state.name)).accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        if (state.working) return
        if (state.retry != null || state.status == R.string.ws_unreadable) {
            page.action(R.string.ws_retry) { if (available()) files.load(session, state.retry) }
        }
        page.action(R.string.ws_pick, primary = true) {
            pick { importFile.launch(arrayOf("*/*")) }
        }.id = R.id.workspaceImport
        if (state.rows.isEmpty()) {
            if (state.status == null) page.label(page.body, getString(R.string.ws_empty), note = true)
            return
        }
        page.heading(R.string.ws_list)
        val list = page.card()
        state.rows.forEach { (name, size) ->
            page.label(list, name + "\n" + Formatter.formatFileSize(requireContext(), size)).apply {
                minHeight = resources.getDimensionPixelSize(R.dimen.notify_settings_action_height)
                contentDescription = getString(R.string.ws_export, name)
                isFocusable = true
                setOnClickListener { pick { exporting = name; exportFile.launch(name) } }
            }
        }
    }

    companion object {
        private const val SESSION = "workspace-session"
        private const val EXPORT = "export-name"
        fun create(id: String) = WorkspaceDialog().apply { arguments = bundleOf(SESSION to id) }
    }
}

internal class WorkspaceFiles(application: Application) : AndroidViewModel(application) {
    data class Transfer(val uri: Uri, val export: String?)
    data class State(
        val allowed: Boolean = true,
        val working: Boolean = false,
        val status: Int? = null,
        val name: String = "",
        val retry: Transfer? = null,
        val rows: List<Pair<String, Long>> = emptyList(),
    )

    val state = MutableLiveData<State>()

    fun load(session: String, transfer: Transfer? = null) {
        val app = getApplication<Application>()
        if (!ChatToolPolicy(app).enabled(ChatCapability.FILES)) {
            state.value = State(allowed = false)
            return
        }
        if (state.value?.working == true) return
        state.value = State(working = true, status = if (transfer == null) R.string.ws_load else R.string.ws_running)
        viewModelScope.launch {
            state.value = withContext(Dispatchers.IO) {
                val workspace = ChatWorkspace(app, session)
                val result = if (transfer == null) State() else copy(workspace, transfer)
                try {
                    result.copy(rows = workspace.files().map { it.name to it.length() })
                } catch (_: Exception) {
                    if (result.status != null) result else State(status = R.string.ws_unreadable)
                }
            }
        }
    }

    private fun copy(workspace: ChatWorkspace, transfer: Transfer): State {
        val resolver = getApplication<Application>().contentResolver
        val uri = transfer.uri
        val export = transfer.export
        return try {
            if (export == null) {
                val name = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                    .use { cursor ->
                        val index = cursor?.getColumnIndex(OpenableColumns.DISPLAY_NAME) ?: -1
                        if (index >= 0 && cursor?.moveToFirst() == true) cursor.getString(index) else null
                    } ?: error("Missing file name")
                requireNotNull(resolver.openInputStream(uri)).use { workspace.save(name, it) }
                State(status = R.string.ws_imported, name = name)
            } else {
                workspace.open(export).use { input ->
                    requireNotNull(resolver.openOutputStream(uri, "wt")).use { input.copyTo(it) }
                }
                State(status = R.string.ws_exported, name = export)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            State(status = R.string.ws_error, retry = transfer)
        }
    }
}
