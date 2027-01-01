package com.example.qqaihelper.ui

import android.app.Dialog
import android.content.Intent
import android.graphics.Typeface
import android.os.Bundle
import android.text.InputType
import android.util.Log
import android.view.View
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.example.qqaihelper.BuildConfig
import com.example.qqaihelper.HomeActivity
import com.example.qqaihelper.R
import com.example.qqaihelper.agent.ChatCapability
import com.example.qqaihelper.agent.ChatToolPolicy
import com.example.qqaihelper.data.AppGraph
import com.example.qqaihelper.tools.RelearnToolAgent
import com.example.qqaihelper.tools.ToolHealthChecker
import com.example.qqaihelper.tools.ToolRecovery
import com.example.qqaihelper.tools.ToolRepository
import com.example.qqaihelper.tools.ToolRepository.Tool
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.switchmaterial.SwitchMaterial
import java.io.File
import java.time.Instant
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class ToolsFragment : Fragment(R.layout.fragment_tools) {
    private data class Entry(
        val tool: Tool,
        val approval: ToolRepository.Approval?,
        val canReview: Boolean,
        val canEnable: Boolean,
        val lineageCount: Int,
    ) {
        val formats get() = tool.extensions.joinToString(", ") { ".$it" }
    }

    private lateinit var graph: AppGraph
    private val repository get() = graph.toolRepository
    private var loading: Job? = null
    private var mutating = false
    private var details: ToolsPage? = null
    private var detailsId: Long? = null
    private var actionDialog: Dialog? = null
    private var imports: ToolsImportPanel? = null
    private val packagePicker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) imports?.importFile(uri)
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        graph = HomeActivity.graphFor(requireContext().applicationContext)
        detailsId = savedInstanceState?.getLong("tools.details")?.takeIf { it > 0 }
        val policy = ChatToolPolicy(requireContext())
        childFragmentManager.setFragmentResultListener(ToolsPermissionsDialog.SAVED, viewLifecycleOwner) { _, _ ->
            details?.body?.findViewWithTag<TextView>("tools-chat-status")?.text = chatStatus()
        }
        view.findViewById<SwitchMaterial>(R.id.chatCreateSchedule).apply {
            isChecked = policy.creationEnabled
            setOnCheckedChangeListener { _, enabled -> policy.creationEnabled = enabled }
        }
        view.findViewById<View>(R.id.chatPermissions).setOnClickListener { permissions() }
        view.findViewById<View>(R.id.pythonPackages).setOnClickListener {
            PipPackagesDialog().show(childFragmentManager, "pip-packages")
        }
        view.findViewById<View>(R.id.toolsHealthAction).setOnClickListener { checkHealth(view) }
        imports = ToolsImportPanel(
            view, graph, viewLifecycleOwner.lifecycleScope, savedInstanceState,
            pick = { packagePicker.launch(arrayOf("application/zip", "application/octet-stream")) },
            security = ::security, refresh = { refresh() },
        )
    }

    override fun onResume() {
        super.onResume()
        imports?.render()
        refresh()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        imports?.save(outState)
        detailsId?.let { outState.putLong("tools.details", it) }
    }

    override fun onDestroyView() {
        loading?.cancel()
        loading = null
        actionDialog?.dismiss()
        actionDialog = null
        details?.dismiss()
        details = null
        imports = null
        mutating = false
        super.onDestroyView()
    }

    private fun permissions() {
        ToolsPermissionsDialog().show(childFragmentManager, "tools-access")
    }

    private fun chatStatus(): String {
        val policy = ChatToolPolicy(requireContext())
        val ready = policy.enabled(ChatCapability.FILES) && policy.enabled(ChatCapability.PACKAGES)
        return getString(if (ready) R.string.tools_chat_on else R.string.tools_chat_off)
    }

    private fun security() {
        startActivity(Intent(requireContext(), SecuritySettingsActivity::class.java))
    }

    private fun message(textId: Int?) {
        view?.findViewById<TextView>(R.id.toolsCatalogMessage)?.apply {
            isVisible = textId != null
            if (textId != null) setText(textId)
        }
    }

    private fun refresh(result: Int? = null) {
        val root = view ?: return
        loading?.cancel()
        loading = viewLifecycleOwner.lifecycleScope.launch {
            val entries = try {
                withContext(Dispatchers.IO) {
                    graph.ensureDocumentCatalog()
                    repository.listByLru().map { tool ->
                        Entry(tool, repository.approvalFor(tool.id), repository.canReviewReplacement(tool),
                            tool.status == ToolRepository.STATUS_STALE && repository.canEnable(tool.id),
                            if (tool.builtin) 0 else repository.thirdPartyLineageCount(tool.id))
                    }
                }
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (error: Exception) {
                Log.w(TAG, "Catalog failed: ${error.javaClass.simpleName}")
                message(R.string.tools_catalog_read_error)
                return@launch
            }
            message(when {
                mutating -> R.string.tools_action_in_progress
                result != null -> result
                entries.isEmpty() -> R.string.tools_catalog_empty
                else -> null
            })
            root.findViewById<View>(R.id.toolsHealthSection).isVisible = entries.any {
                it.tool.builtin && File(it.tool.scriptPath).name == "docx_to_markdown.py"
            }
            val catalog = root.findViewById<LinearLayout>(R.id.toolsCatalogRows)
            catalog.removeAllViews()
            entries.forEach { addRow(catalog, it) }
            if (details == null && detailsId != null && !mutating) {
                val entry = entries.find { it.tool.id == detailsId }
                if (entry != null) showDetails(entry) else detailsId = null
            }
        }
    }

    private fun checkHealth(root: View) {
        val action = root.findViewById<View>(R.id.toolsHealthAction)
        if (!action.isEnabled) return
        action.isEnabled = false
        val status = root.findViewById<TextView>(R.id.toolsHealthStatus)
        status.isVisible = true
        status.setText(R.string.tools_action_in_progress)
        viewLifecycleOwner.lifecycleScope.launch {
            try {
                val results = graph.checkBuiltInToolHealth().values
                status.text = getString(R.string.tools_health_summary,
                    results.count { it == ToolHealthChecker.Status.HEALTHY },
                    results.count { it == ToolHealthChecker.Status.STALE },
                    results.count { it == ToolHealthChecker.Status.UNKNOWN })
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (error: Exception) {
                Log.w(TAG, "Health check failed: ${error.javaClass.simpleName}")
                status.setText(R.string.tools_health_failed)
            } finally {
                action.isEnabled = true
            }
            refresh()
        }
    }

    private fun status(entry: Entry): String = getString(when (entry.tool.status) {
        ToolRepository.STATUS_NORMAL -> if (entry.tool.builtin || graph.thirdPartyToolPolicy.isEnabled())
            R.string.tools_enabled else R.string.tools_needs_access
        ToolRepository.STATUS_STALE -> if (entry.tool.recoveryReason != null)
            R.string.tools_check_needed else R.string.tools_disabled
        ToolRepository.STATUS_PENDING -> R.string.tools_pending
        ToolRepository.STATUS_REJECTED -> R.string.tools_rejected
        else -> R.string.tools_unavailable
    })

    // The bundled catalog stores English metadata. Never translate a user's tool names.
    private fun Tool.displayText(descriptionOnly: Boolean = false): String {
        val original = if (descriptionOnly) description else name
        if (!builtin) return original
        return getString(when (extensions.singleOrNull()) {
            "pdf" -> if (descriptionOnly) R.string.tools_pdf_description else R.string.tools_pdf_name
            "xlsx" -> if (descriptionOnly) R.string.tools_xlsx_description else R.string.tools_xlsx_name
            "docx" -> if (descriptionOnly) R.string.tools_docx_description else R.string.tools_docx_name
            else -> return original
        })
    }

    private fun addRow(catalog: LinearLayout, entry: Entry) {
        val tool = entry.tool
        val title = tool.displayText()
        val row = layoutInflater.inflate(R.layout.tools_catalog_row, catalog, false)
        row.findViewById<View>(R.id.toolsDivider).isVisible = catalog.childCount > 0
        row.findViewById<TextView>(R.id.toolsName).text = title
        val summary = "${status(entry)} · ${entry.formats}"
        row.findViewById<TextView>(R.id.toolsStatus).text = summary
        row.findViewById<View>(R.id.toolsDetailsButton).apply {
            tag = "tool-details-${tool.id}"
            contentDescription = getString(R.string.tools_details, title, summary)
            setOnClickListener { if (!mutating) showDetails(entry) }
            if (entry.lineageCount > 0) setOnLongClickListener {
                if (!mutating) delete(entry)
                true
            }
        }
        row.findViewById<SwitchMaterial>(R.id.toolsToggle).apply {
            tag = "tool-toggle-${tool.id}"
            isChecked = tool.status == ToolRepository.STATUS_NORMAL
            isEnabled = !mutating && (isChecked || entry.canEnable)
            contentDescription = getString(if (isChecked) R.string.tools_switch_disable
                else R.string.tools_switch_enable, title)
            setOnCheckedChangeListener { _, enabled ->
                if (mutating) {
                    isChecked = !enabled
                    return@setOnCheckedChangeListener
                }
                if (enabled && !tool.builtin && !graph.thirdPartyToolPolicy.isEnabled()) {
                    isChecked = false
                    showDetails(entry)
                } else if (!enabled && entry.approval != null) {
                    // Reviewed scripts cannot be switched back on with setStatus.
                    isChecked = true
                    confirm(tool.name, getString(R.string.tools_disable_confirm), R.string.tools_status_disable_action) {
                        changeStatus(tool.id, false)
                    }
                } else changeStatus(tool.id, enabled)
            }
        }
        catalog.addView(row)
    }

    private fun showDetails(entry: Entry) {
        details?.dismiss()
        val tool = entry.tool
        val page = ToolsPage(requireContext(), tool.displayText())
        details = page
        detailsId = tool.id
        page.setOnDismissListener {
            if (details === page) {
                details = null
                detailsId = null
            }
        }
        val summary = page.card()
        page.label(summary, tool.displayText(descriptionOnly = true))
        page.label(summary, "${status(entry)} · ${getString(R.string.tools_usage, tool.useCount)}", note = true)
        val allowed = graph.thirdPartyToolPolicy.isEnabled()
        if (!tool.builtin && !allowed) {
            page.label(summary, getString(R.string.tools_permission_off), note = true)
            page.action(R.string.tools_import_security_action, primary = true) {
                // Keep detailsId so onResume can reopen this tool with the new policy.
                details = null
                page.dismiss()
                security()
            }
        }
        when (tool.status) {
            ToolRepository.STATUS_PENDING -> when {
                entry.canReview -> page.action(R.string.tools_review_action, primary = true) {
                    reviewReplacement(tool)
                }
                tool.predecessorId != null -> page.label(summary, getString(R.string.tools_review_blocked), true)
                allowed && !tool.builtin -> page.action(R.string.tools_pending_review_action, primary = true) {
                    reviewNew(tool)
                }
            }
            ToolRepository.STATUS_STALE -> if (!tool.builtin && allowed) {
                if (entry.approval != null) page.label(summary, getString(R.string.tools_repair_needed), true)
                page.action(R.string.tools_repair_action, primary = true) { repair(tool) }
                page.action(R.string.tools_relearn_action) { relearn(tool) }
            }
        }

        val info = page.card()
        fun field(label: Int, value: String) {
            page.label(info, getString(label), note = true)
            page.label(info, value)
        }
        field(R.string.tools_formats, entry.formats)
        field(R.string.tools_source, when {
            tool.builtin -> getString(R.string.tools_source_builtin)
            tool.predecessorId != null -> getString(R.string.tools_source_replacement, tool.predecessorId)
            else -> getString(R.string.tools_source_external)
        })
        // The catalog has a local ID and review history, but no author or release metadata.
        field(R.string.tools_author, getString(R.string.tools_missing))
        field(R.string.tools_version, if (tool.builtin) getString(R.string.tools_built_in_version, BuildConfig.VERSION_NAME)
            else getString(R.string.tools_local_version, tool.id))
        entry.approval?.let {
            page.label(info, getString(if (tool.predecessorId == null) R.string.tools_approved
                else R.string.tools_replacement_approved, it.approvedBy, it.approvedAt), note = true)
        }
        field(R.string.tools_failure, getString(when {
            tool.recoveryReason == "sample_mismatch" -> R.string.tools_failure_sample
            tool.recoveryReason != null || tool.failureCount > 0 -> R.string.tools_failure_conversion
            else -> R.string.tools_no_failure
        }))

        page.heading(R.string.tools_permission)
        val access = page.card()
        page.label(access, getString(if (tool.builtin) R.string.tools_permission_builtin
            else R.string.tools_permission_external))
        page.label(access, chatStatus(), true).tag = "tools-chat-status"
        page.action(R.string.tools_chat_access) { permissions() }
        if (entry.lineageCount > 0) page.action(R.string.tools_delete_action, destructive = true) { delete(entry) }
        page.show()
    }

    private fun changeStatus(id: Long, enabled: Boolean) {
        mutate(null, R.string.tools_status_failed) {
            repository.setStatus(id, if (enabled) ToolRepository.STATUS_NORMAL else ToolRepository.STATUS_STALE)
        }
    }

    private fun confirm(title: String, prompt: String, button: Int, execute: () -> Unit) {
        if (mutating) return
        actionDialog = MaterialAlertDialogBuilder(requireContext())
            .setTitle(title)
            .setMessage(prompt)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(button) { _, _ -> execute() }
            .show()
    }

    private fun delete(entry: Entry) {
        if (entry.tool.builtin || entry.lineageCount <= 0) return
        confirm(getString(R.string.tools_delete_title),
            entry.tool.name + "\n\n" + getString(R.string.tools_delete_message, entry.lineageCount),
            R.string.tools_delete_confirm) {
            mutate(R.string.tools_delete_success, R.string.tools_delete_failed) {
                ToolRecovery(repository).deleteLineage(entry.tool.id, entry.lineageCount)
            }
        }
    }

    private fun relearn(tool: Tool) {
        if (!graph.thirdPartyToolPolicy.isEnabled() || tool.builtin || tool.status != ToolRepository.STATUS_STALE) return
        confirm(getString(R.string.tools_relearn_action), getString(R.string.tools_relearn_confirm),
            R.string.tools_relearn_action) {
            mutate(R.string.tools_relearn_success, R.string.tools_relearn_failed) {
                val reason = if (tool.recoveryReason == "sample_mismatch") RelearnToolAgent.FailureReason.SAMPLE_MISMATCH
                    else RelearnToolAgent.FailureReason.REPEATED_CONVERSION_FAILURE
                graph.relearnToolAgent.relearn(tool.id, reason)
            }
        }
    }

    private fun repair(tool: Tool) {
        if (!graph.thirdPartyToolPolicy.isEnabled()) return
        loadForReview(R.string.tools_repair_failed, { repository.readManualRepairSource(tool.id) }) { source ->
            val page = ToolsPage(requireContext(), getString(R.string.tools_repair_action))
            val card = page.card()
            page.label(card, getString(R.string.tools_repair_hint), true)
            val editor = EditText(page.context).apply {
                id = R.id.toolRepairSource
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or
                    InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
                typeface = Typeface.MONOSPACE
                textSize = 14f
                minLines = 8
                hint = getString(R.string.tools_source_label)
                setText(source)
            }
            card.addView(editor)
            page.action(R.string.tools_repair_save, primary = true) {
                val edited = editor.text.toString()
                if (edited.isBlank()) {
                    editor.error = getString(R.string.tools_repair_failed)
                    return@action
                }
                mutate(null, R.string.tools_repair_failed) {
                    check(graph.thirdPartyToolPolicy.isEnabled())
                    ToolRecovery(repository).saveManualRepair(tool.id, edited)
                }
            }.id = android.R.id.button1
            page
        }
    }

    private fun reviewReplacement(tool: Tool) {
        loadForReview(R.string.tools_review_unavailable, { repository.reviewReplacement(tool.id) }) { review ->
            val page = ToolsPage(requireContext(), getString(R.string.tools_review_action))
            val content = page.card()
            page.label(content, getString(R.string.tools_permission_external), note = true)
            page.label(content, getString(R.string.tools_review_details, review.predecessor.name,
                review.candidate.extensions.joinToString(", ") { ".$it" }, review.predecessor.description,
                review.candidate.description, review.predecessorSource ?: getString(R.string.tools_review_previous_source_unavailable),
                review.source)).apply {
                typeface = Typeface.MONOSPACE
                textSize = 14f
                setTextIsSelectable(true)
            }
            page.action(R.string.tools_review_confirm, primary = true) {
                mutate(R.string.tools_review_success, R.string.tools_review_failed) {
                    repository.approveReviewedReplacement(review, REVIEWER, Instant.ofEpochMilli(graph.clock.now()).toString())
                }
            }.id = android.R.id.button1
            page
        }
    }

    private fun reviewNew(tool: Tool) {
        if (!graph.thirdPartyToolPolicy.isEnabled() || tool.builtin || tool.status != ToolRepository.STATUS_PENDING ||
            tool.predecessorId != null) return
        val approvals = graph.toolApprovalRepository
        loadForReview(R.string.tools_pending_review_unavailable, { approvals.review(tool.id) }) { review ->
            val page = ToolsPage(requireContext(), getString(R.string.tools_pending_review_title))
            val card = page.card()
            page.label(card, getString(R.string.tools_pending_review_details, review.tool.name,
                review.tool.extensions.joinToString(", ") { ".$it" }, review.tool.description))
            page.label(card, getString(R.string.tools_permission_external), note = true)
            page.label(card, review.source).apply {
                typeface = Typeface.MONOSPACE
                textSize = 14f
                setTextIsSelectable(true)
            }
            val acknowledgement = CheckBox(page.context).apply {
                id = R.id.toolPendingReviewAcknowledgement
                setText(R.string.tools_pending_review_acknowledgement)
                minimumHeight = resources.getDimensionPixelSize(R.dimen.notify_touch_target_min)
            }
            page.body.addView(acknowledgement)
            val approve = page.action(R.string.tools_pending_review_approve, primary = true) {
                mutate(R.string.tools_pending_review_approved, R.string.tools_pending_review_failed) {
                    check(graph.thirdPartyToolPolicy.isEnabled())
                    approvals.approve(review, REVIEWER, Instant.ofEpochMilli(graph.clock.now()).toString())
                }
            }.apply {
                id = android.R.id.button1
                isEnabled = false
            }
            fun updateApproval() {
                approve.isEnabled = acknowledgement.isChecked && card.height > 0 &&
                    page.scroll.scrollY + page.scroll.height >= card.bottom
            }
            page.scroll.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> updateApproval() }
            page.scroll.setOnScrollChangeListener { _, _, _, _, _ -> updateApproval() }
            acknowledgement.setOnCheckedChangeListener { _, _ -> updateApproval() }
            page.action(R.string.tools_pending_review_reject, destructive = true) {
                mutate(R.string.tools_pending_review_rejected, R.string.tools_pending_review_failed) {
                    approvals.reject(review, REVIEWER, Instant.ofEpochMilli(graph.clock.now()).toString())
                }
            }.id = android.R.id.button3
            page
        }
    }

    private fun <T> loadForReview(errorText: Int, load: () -> T, build: (T) -> ToolsPage) {
        if (mutating) return
        val owner = details ?: return
        mutating = true
        viewLifecycleOwner.lifecycleScope.launch {
            try {
                val snapshot = withContext(Dispatchers.IO) { load() }
                if (owner.isShowing) actionDialog = build(snapshot).also { it.show() }
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (error: Exception) {
                Log.w(TAG, "Review failed: ${error.javaClass.simpleName}")
                owner.dismiss()
                message(errorText)
            } finally {
                mutating = false
            }
        }
    }

    private fun mutate(success: Int?, failure: Int, action: suspend () -> Unit) {
        if (mutating) return
        mutating = true
        actionDialog?.dismiss()
        details?.dismiss()
        detailsId = null
        message(R.string.tools_action_in_progress)
        viewLifecycleOwner.lifecycleScope.launch {
            val result = try {
                withContext(Dispatchers.IO) { action() }
                success
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (error: Exception) {
                Log.w(TAG, "Tool action failed: ${error.javaClass.simpleName}")
                failure
            } finally {
                mutating = false
            }
            refresh(result)
        }
    }

    private companion object {
        const val TAG = "ToolsFragment"
        const val REVIEWER = "local-device-user"
    }
}
