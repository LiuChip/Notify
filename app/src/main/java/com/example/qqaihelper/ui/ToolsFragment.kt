package com.example.qqaihelper.ui

import android.content.Intent
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.text.InputType
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.core.view.ViewCompat
import androidx.core.view.isVisible
import androidx.core.widget.TextViewCompat
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.example.qqaihelper.HomeActivity
import com.example.qqaihelper.agent.ChatCapability
import com.example.qqaihelper.agent.ChatToolPolicy
import com.example.qqaihelper.R
import com.example.qqaihelper.tools.ToolHealthChecker
import com.example.qqaihelper.tools.ToolRecovery
import com.example.qqaihelper.tools.ToolRepository
import com.example.qqaihelper.tools.RelearnToolAgent
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.switchmaterial.SwitchMaterial
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java.io.File
import java.time.Instant
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Displays the persisted tool catalog and lets the user review linked replacements. */
class ToolsFragment : Fragment(R.layout.fragment_tools) {
    private var reviewDialog: AlertDialog? = null
    private var importDialog: AlertDialog? = null
    private var actionDialog: AlertDialog? = null
    private var packageSelectionHandler: ((Uri?) -> Unit)? = null
    private var refreshCatalog: (() -> Unit)? = null
    private val packagePicker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        packageSelectionHandler?.invoke(uri)
    }

    override fun onResume() {
        super.onResume()
        refreshCatalog?.invoke()
    }

    override fun onDestroyView() {
        reviewDialog?.dismiss()
        reviewDialog = null
        importDialog?.dismiss()
        importDialog = null
        actionDialog?.dismiss()
        actionDialog = null
        packageSelectionHandler = null
        refreshCatalog = null
        super.onDestroyView()
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val appContext = requireContext().applicationContext
        val chatPolicy = ChatToolPolicy(appContext)
        view.findViewById<SwitchMaterial>(R.id.chatCreateSchedule).apply {
            isChecked = chatPolicy.creationEnabled
            setOnCheckedChangeListener { _, enabled -> chatPolicy.creationEnabled = enabled }
        }
        view.findViewById<View>(R.id.chatPermissions).setOnClickListener {
            val groups = ChatCapability.entries.filterNot { it == ChatCapability.CREATE }
            val checked = BooleanArray(groups.size) { chatPolicy.enabled(groups[it]) }
            MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.chat_permissions)
                .setMultiChoiceItems(R.array.chat_permission_groups, checked) { _, i, value -> checked[i] = value }
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(android.R.string.ok) { _, _ ->
                    groups.forEachIndexed { i, group -> chatPolicy.setEnabled(group, checked[i]) }
                }.show()
        }
        view.findViewById<View>(R.id.pythonPackages).setOnClickListener {
            PipPackagesDialog().show(childFragmentManager, "pip-packages")
        }
        val message = view.findViewById<TextView>(R.id.toolsCatalogMessage)
        val catalog = view.findViewById<LinearLayout>(R.id.toolsCatalogRows)
        val scope = viewLifecycleOwner.lifecycleScope
        val graph = HomeActivity.graphFor(appContext)
        val repository = graph.toolRepository
        val importFileButton = view.findViewById<View>(R.id.toolsImportFileButton)
        val importUrlButton = view.findViewById<View>(R.id.toolsImportUrlButton)
        val importSecurityButton = view.findViewById<View>(R.id.toolsImportSecurityButton)
        val importNotice = view.findViewById<TextView>(R.id.toolsImportNotice)
        var checking = false
        var importing = false
        var importStatusMessage: String? = null
        var healthMessage: String? = null
        var mutating = false
        lateinit var refresh: () -> Unit
        lateinit var review: (ToolRepository.Tool) -> Unit

        fun showMessage(resource: Int) {
            message.setText(resource)
            message.isVisible = true
        }

        fun runImport(action: suspend () -> ToolRepository.Tool) {
            if (importing) return
            if (!graph.thirdPartyToolPolicy.isEnabled()) {
                showMessage(R.string.tools_import_disabled_notice)
                refresh()
                return
            }
            importing = true
            importStatusMessage = null
            refresh()
            scope.launch {
                try {
                    val tool = withContext(Dispatchers.IO) { action() }
                    importStatusMessage = getString(R.string.tools_import_added_pending, tool.name)
                } catch (e: CancellationException) {
                    throw e
                } catch (error: Exception) {
                    Log.w("ToolsFragment", "Third-party tool import failed: ${error.javaClass.simpleName}")
                    importStatusMessage = getString(R.string.tools_import_failed)
                } finally {
                    importing = false
                    refresh()
                }
            }
        }

        fun showUrlImportDialog() {
            if (!graph.thirdPartyToolPolicy.isEnabled()) {
                showMessage(R.string.tools_import_disabled_notice)
                refresh()
                return
            }
            val input = EditText(requireContext()).apply {
                hint = getString(R.string.tools_import_url_hint)
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
                setSingleLine(true)
            }
            importDialog = MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.tools_import_url_title)
                .setView(input)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.tools_import_url_confirm) { _, _ ->
                    runImport { graph.toolImporter.importFromUrl(input.text.toString()) }
                }
                .show()
        }

        importFileButton.setOnClickListener {
            if (!graph.thirdPartyToolPolicy.isEnabled()) {
                showMessage(R.string.tools_import_disabled_notice)
                refresh()
            } else {
                packagePicker.launch(arrayOf("application/zip", "application/octet-stream"))
            }
        }
        importUrlButton.setOnClickListener { showUrlImportDialog() }
        importSecurityButton.setOnClickListener {
            startActivity(Intent(requireContext(), SecuritySettingsActivity::class.java))
        }

        fun repair(tool: ToolRepository.Tool) {
            if (mutating || !graph.thirdPartyToolPolicy.isEnabled()) return
            mutating = true
            scope.launch {
                val source = try {
                    withContext(Dispatchers.IO) { repository.readManualRepairSource(tool.id) }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    mutating = false
                    showMessage(R.string.tools_repair_failed)
                    return@launch
                }
                val editor = EditText(requireContext()).apply {
                    id = R.id.toolRepairSource
                    typeface = Typeface.MONOSPACE
                    inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or
                        InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
                    maxLines = 12
                    setText(source)
                }
                var saving = false
                val dialog = MaterialAlertDialogBuilder(requireContext())
                    .setTitle(R.string.tools_repair_action)
                    .setView(editor)
                    .setNegativeButton(android.R.string.cancel, null)
                    .setPositiveButton(R.string.tools_repair_save) { _, _ ->
                        saving = true
                        val editedSource = editor.text.toString()
                        scope.launch {
                            try {
                                withContext(Dispatchers.IO) {
                                    check(graph.thirdPartyToolPolicy.isEnabled())
                                    ToolRecovery(repository).saveManualRepair(tool.id, editedSource)
                                }
                                refresh()
                            } catch (e: CancellationException) {
                                throw e
                            } catch (_: Exception) {
                                showMessage(R.string.tools_repair_failed)
                            } finally {
                                mutating = false
                            }
                        }
                    }
                    .create()
                reviewDialog = dialog
                dialog.setOnDismissListener {
                    reviewDialog = null
                    if (!saving) mutating = false
                }
                dialog.show()
            }
        }

        fun relearn(tool: ToolRepository.Tool) {
            if (mutating || !graph.thirdPartyToolPolicy.isEnabled() || tool.builtin || tool.status != ToolRepository.STATUS_STALE) return
            mutating = true
            refresh()
            scope.launch {
                try {
                    val reason = if (tool.recoveryReason == "sample_mismatch") {
                        RelearnToolAgent.FailureReason.SAMPLE_MISMATCH
                    } else {
                        RelearnToolAgent.FailureReason.REPEATED_CONVERSION_FAILURE
                    }
                    withContext(Dispatchers.IO) { graph.relearnToolAgent.relearn(tool.id, reason) }
                    showMessage(R.string.tools_relearn_success)
                } catch (e: CancellationException) {
                    throw e
                } catch (error: Exception) {
                    Log.w("ToolsFragment", "Tool relearning failed: ${error.javaClass.simpleName}")
                    showMessage(R.string.tools_relearn_failed)
                } finally {
                    mutating = false
                    if (this@ToolsFragment.view === view) refresh()
                }
            }
        }

        fun delete(tool: ToolRepository.Tool, versionCount: Int) {
            if (mutating || versionCount <= 0 || tool.builtin) return
            mutating = true
            var confirmed = false
            val dialog = MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.tools_delete_title)
                .setMessage(getString(R.string.tools_delete_message, versionCount))
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.tools_delete_confirm) { _, _ ->
                    confirmed = true
                    scope.launch {
                        try {
                            withContext(Dispatchers.IO) {
                                ToolRecovery(repository).deleteLineage(tool.id, versionCount)
                            }
                            showMessage(R.string.tools_delete_success)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (error: Exception) {
                            Log.w("ToolsFragment", "Tool deletion failed: ${error.javaClass.simpleName}")
                            showMessage(R.string.tools_delete_failed)
                        } finally {
                            mutating = false
                            if (this@ToolsFragment.view === view) refresh()
                        }
                    }
                }
                .create()
            actionDialog = dialog
            dialog.setOnDismissListener {
                actionDialog = null
                if (!confirmed) {
                    mutating = false
                    if (this@ToolsFragment.view === view) refresh()
                }
            }
            dialog.show()
        }

        fun reviewPending(tool: ToolRepository.Tool) {
            if (mutating || !graph.thirdPartyToolPolicy.isEnabled() || tool.builtin ||
                tool.status != ToolRepository.STATUS_PENDING || tool.predecessorId != null) return
            mutating = true
            scope.launch {
                val review = try {
                    withContext(Dispatchers.IO) { graph.toolApprovalRepository.review(tool.id) }
                } catch (e: CancellationException) {
                    throw e
                } catch (error: Exception) {
                    Log.w("ToolsFragment", "Could not load pending tool review: ${error.javaClass.simpleName}")
                    mutating = false
                    showMessage(R.string.tools_pending_review_unavailable)
                    return@launch
                }
                val context = requireContext()
                // Keep the acknowledgement and all actions visible even with long descriptions.
                val spacing = resources.getDimensionPixelSize(R.dimen.tools_catalog_spacing)
                val sourceScroll = android.widget.ScrollView(context).apply {
                    addView(LinearLayout(context).apply {
                        orientation = LinearLayout.VERTICAL
                        addView(TextView(context).apply {
                            text = getString(R.string.tools_pending_review_details, review.tool.name,
                                review.tool.extensions.joinToString(", ") { ".$it" }, review.tool.description)
                        })
                        addView(TextView(context).apply {
                            typeface = Typeface.MONOSPACE
                            setPadding(0, spacing, 0, spacing)
                            text = review.source
                        })
                    })
                }
                val acknowledgement = android.widget.CheckBox(context).apply {
                    id = R.id.toolPendingReviewAcknowledgement
                    setText(R.string.tools_pending_review_acknowledgement)
                }
                val content = LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(spacing, 0, spacing, 0)
                    val height = minOf(resources.getDimensionPixelSize(R.dimen.tools_review_max_height),
                        resources.displayMetrics.heightPixels / 3)
                    addView(sourceScroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, height, 1f))
                    addView(acknowledgement)
                }
                var decisionMade = false
                val dialog = MaterialAlertDialogBuilder(context)
                    .setTitle(R.string.tools_pending_review_title)
                    .setView(content)
                    .setNegativeButton(android.R.string.cancel, null)
                    .setNeutralButton(R.string.tools_pending_review_reject, null)
                    .setPositiveButton(R.string.tools_pending_review_approve, null)
                    .create()
                actionDialog = dialog
                dialog.setOnShowListener {
                    val approve = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
                    val reject = dialog.getButton(AlertDialog.BUTTON_NEUTRAL)
                    fun updateApproveEnabled() {
                        val fullSourceViewed = sourceScroll.getChildAt(0).height <= sourceScroll.height ||
                            sourceScroll.scrollY + sourceScroll.height >= sourceScroll.getChildAt(0).height
                        approve.isEnabled = acknowledgement.isChecked && fullSourceViewed
                    }
                    approve.isEnabled = false
                    sourceScroll.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> updateApproveEnabled() }
                    sourceScroll.setOnScrollChangeListener { _, _, _, _, _ -> updateApproveEnabled() }
                    acknowledgement.setOnCheckedChangeListener { _, _ -> updateApproveEnabled() }
                    updateApproveEnabled()
                    approve.setOnClickListener {
                        decisionMade = true
                        dialog.dismiss()
                        scope.launch {
                            try {
                                withContext(Dispatchers.IO) {
                                    graph.toolApprovalRepository.approve(review, "local-device-user",
                                        Instant.ofEpochMilli(graph.clock.now()).toString())
                                }
                                showMessage(R.string.tools_pending_review_approved)
                            } catch (e: CancellationException) {
                                throw e
                            } catch (error: Exception) {
                                Log.w("ToolsFragment", "Could not approve pending tool: ${error.javaClass.simpleName}")
                                showMessage(R.string.tools_pending_review_failed)
                            } finally {
                                mutating = false
                                if (this@ToolsFragment.view === view) refresh()
                            }
                        }
                    }
                    reject.setOnClickListener {
                        decisionMade = true
                        dialog.dismiss()
                        scope.launch {
                            try {
                                withContext(Dispatchers.IO) {
                                    graph.toolApprovalRepository.reject(review, "local-device-user",
                                        Instant.ofEpochMilli(graph.clock.now()).toString())
                                }
                                showMessage(R.string.tools_pending_review_rejected)
                            } catch (e: CancellationException) {
                                throw e
                            } catch (error: Exception) {
                                Log.w("ToolsFragment", "Could not reject pending tool: ${error.javaClass.simpleName}")
                                showMessage(R.string.tools_pending_review_failed)
                            } finally {
                                mutating = false
                                if (this@ToolsFragment.view === view) refresh()
                            }
                        }
                    }
                }
                dialog.setOnDismissListener {
                    actionDialog = null
                    if (!decisionMade) {
                        mutating = false
                        if (this@ToolsFragment.view === view) refresh()
                    }
                }
                dialog.show()
            }
        }

        refresh = {
            scope.launch {
                val rows = try {
                    withContext(Dispatchers.IO) {
                        graph.ensureDocumentCatalog()
                        repository.listByLru().map { tool ->
                            Triple(tool, repository.canReviewReplacement(tool), repository.thirdPartyLineageCount(tool.id))
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w("ToolsFragment", "Could not read tool catalog: ${e.javaClass.simpleName}")
                    showMessage(R.string.tools_catalog_read_error)
                    return@launch
                }
                val thirdPartyEnabled = graph.thirdPartyToolPolicy.isEnabled()
                importNotice.setText(if (thirdPartyEnabled) R.string.tools_import_enabled_notice else R.string.tools_import_disabled_notice)
                val importButtonsEnabled = thirdPartyEnabled && !importing
                importFileButton.isEnabled = importButtonsEnabled
                importUrlButton.isEnabled = importButtonsEnabled
                catalog.removeAllViews()
                val importStatus = importStatusMessage
                if (rows.isEmpty()) {
                    if (importStatus == null) showMessage(R.string.tools_catalog_empty)
                    else {
                        message.text = importStatus
                        message.isVisible = true
                    }
                } else {
                    if (importStatus == null) message.isVisible = false
                    else {
                        message.text = importStatus
                        message.isVisible = true
                    }
                    if (mutating) {
                        message.setText(R.string.tools_action_in_progress)
                        message.isVisible = true
                    }
                    if (rows.any { (tool, _, _) -> tool.builtin && File(tool.scriptPath).name == "docx_to_markdown.py" }) {
                        catalog.addView(MaterialButton(requireContext()).apply {
                            setText(R.string.tools_health_action)
                            isEnabled = !checking
                            setOnClickListener {
                                if (checking) return@setOnClickListener
                                checking = true
                                isEnabled = false
                                scope.launch {
                                    try {
                                        val results = graph.checkBuiltInToolHealth().values
                                        healthMessage = getString(R.string.tools_health_summary,
                                            results.count { it == ToolHealthChecker.Status.HEALTHY },
                                            results.count { it == ToolHealthChecker.Status.STALE },
                                            results.count { it == ToolHealthChecker.Status.UNKNOWN })
                                    } catch (e: CancellationException) {
                                        throw e
                                    } catch (error: Exception) {
                                        Log.w("ToolsFragment", "Tool health check failed: ${error.javaClass.simpleName}")
                                        healthMessage = getString(R.string.tools_health_failed)
                                    } finally {
                                        checking = false
                                    }
                                    refresh()
                                }
                            }
                        })
                        healthMessage?.let { summary ->
                            catalog.addView(TextView(requireContext()).apply {
                                text = summary
                                ViewCompat.setAccessibilityLiveRegion(this, ViewCompat.ACCESSIBILITY_LIVE_REGION_POLITE)
                            })
                        }
                    }
                    rows.forEach { (tool, canReview, lineageCount) ->
                        val canRecover = thirdPartyEnabled && !mutating && !tool.builtin && tool.status == ToolRepository.STATUS_STALE
                        val canDelete = !mutating && !tool.builtin
                        val canReviewNew = thirdPartyEnabled && !mutating && !tool.builtin &&
                            tool.status == ToolRepository.STATUS_PENDING && tool.predecessorId == null
                        catalog.addTool(tool, repository, canReview, { review(tool) },
                            if (canReviewNew) ({ reviewPending(tool) }) else null,
                            if (canRecover) ({ relearn(tool) }) else null,
                            if (canRecover) ({ repair(tool) }) else null,
                            if (canDelete && lineageCount > 0) ({ delete(tool, lineageCount) }) else null) { id, enabled ->
                            if (mutating) return@addTool
                            mutating = true
                            refresh()
                            scope.launch {
                                try {
                                    withContext(Dispatchers.IO) {
                                        repository.setStatus(id, if (enabled) ToolRepository.STATUS_NORMAL else ToolRepository.STATUS_STALE)
                                    }
                                    showMessage(if (enabled) R.string.tools_status_enabled else R.string.tools_status_disabled)
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (_: Exception) {
                                    showMessage(R.string.tools_status_failed)
                                } finally {
                                    mutating = false
                                    if (this@ToolsFragment.view === view) refresh()
                                }
                            }
                        }
                    }
                }
            }
        }

        packageSelectionHandler = { uri ->
            if (uri != null) {
                if (!graph.thirdPartyToolPolicy.isEnabled()) {
                    showMessage(R.string.tools_import_disabled_notice)
                    refresh()
                } else {
                    runImport { graph.toolImporter.importFromUri(uri) }
                }
            }
        }

        review = { tool ->
            if (!mutating) {
                mutating = true
                scope.launch {
                    val result = try {
                        withContext(Dispatchers.IO) { repository.reviewReplacement(tool.id) }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        mutating = false
                        showMessage(R.string.tools_review_unavailable)
                        return@launch
                    }
                    var confirming = false
                    reviewDialog = showReplacementReview(result) {
                        confirming = true
                        scope.launch {
                            try {
                                withContext(Dispatchers.IO) {
                                    repository.approveReviewedReplacement(result, "local-device-user", Instant.ofEpochMilli(graph.clock.now()).toString())
                                }
                                showMessage(R.string.tools_review_success)
                                refresh()
                            } catch (e: CancellationException) {
                                throw e
                            } catch (_: Exception) {
                                showMessage(R.string.tools_review_failed)
                            } finally {
                                mutating = false
                            }
                        }
                    }.also { dialog ->
                        dialog.setOnDismissListener {
                            reviewDialog = null
                            if (!confirming) mutating = false
                        }
                    }
                }
            }
        }


        refreshCatalog = refresh
        refresh()
    }

    private fun showReplacementReview(review: ToolRepository.ReplacementReview, confirm: () -> Unit): AlertDialog {
        val context = requireContext()
        val content = TextView(context).apply {
            typeface = Typeface.MONOSPACE
            val spacing = resources.getDimensionPixelSize(R.dimen.tools_catalog_spacing)
            setPadding(spacing, spacing, spacing, spacing)
            text = getString(R.string.tools_review_details,
                review.predecessor.name,
                review.candidate.extensions.joinToString(", ") { ".$it" },
                review.predecessor.description,
                review.candidate.description,
                review.predecessorSource ?: getString(R.string.tools_review_previous_source_unavailable),
                review.source,
            )
        }
        return MaterialAlertDialogBuilder(context)
            .setTitle(R.string.tools_review_action)
            .setView(android.widget.ScrollView(context).apply { addView(content) })
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.tools_review_confirm) { _, _ -> confirm() }
            .show()
    }

    private fun LinearLayout.addTool(
        tool: ToolRepository.Tool,
        repository: ToolRepository,
        canReview: Boolean,
        review: () -> Unit,
        reviewPending: (() -> Unit)?,
        relearn: (() -> Unit)?,
        repair: (() -> Unit)?,
        delete: (() -> Unit)?,
        status: (Long, Boolean) -> Unit,
    ) {
        val density = resources.displayMetrics.density
        fun dp(value: Int) = (value * density).toInt()

        val card = MaterialCardView(context).apply {
            radius = resources.getDimension(R.dimen.notify_card_corner_radius)
            cardElevation = 0f
            strokeWidth = 0
            setCardBackgroundColor(com.google.android.material.color.MaterialColors.getColor(
                this, com.google.android.material.R.attr.colorSurfaceContainerLow
            ))
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(10) }
            delete?.let { deleteAction -> setOnLongClickListener { deleteAction(); true } }
            isLongClickable = delete != null
            contentDescription = if (delete != null) "${tool.name}，长按删除" else tool.name
        }
        val content = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(14), dp(16), dp(14))
        }
        val header = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
        }
        val labels = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        }
        labels.addView(TextView(context).apply {
            TextViewCompat.setTextAppearance(this, com.google.android.material.R.style.TextAppearance_Material3_TitleMedium)
            text = tool.name
            ViewCompat.setAccessibilityHeading(this, true)
        })
        labels.addView(TextView(context).apply {
            TextViewCompat.setTextAppearance(this, com.google.android.material.R.style.TextAppearance_Material3_BodySmall)
            text = tool.extensions.joinToString(", ") { ".$it" }
        })
        val info = MaterialButton(context, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
            text = "ⓘ"
            contentDescription = "查看 ${tool.name} 的说明"
            minWidth = dp(40)
            minimumWidth = dp(40)
            minHeight = dp(40)
            minimumHeight = dp(40)
            setPadding(dp(4), 0, dp(4), 0)
            setOnClickListener {
                val statusText = when (tool.status) {
                    ToolRepository.STATUS_NORMAL -> "已启用"
                    ToolRepository.STATUS_STALE -> "已停用或需要检查"
                    ToolRepository.STATUS_PENDING -> "等待审核"
                    else -> "不可用"
                }
                MaterialAlertDialogBuilder(context)
                    .setTitle(tool.name)
                    .setMessage("${tool.description}\n\n支持格式：${tool.extensions.joinToString(", ") { ".$it" }}\n状态：$statusText\n使用次数：${tool.useCount}")
                    .setPositiveButton(android.R.string.ok, null)
                    .show()
            }
        }
        val toggleAllowed = tool.status == ToolRepository.STATUS_NORMAL ||
            (tool.status == ToolRepository.STATUS_STALE && repository.canEnable(tool.id))
        val toggle = SwitchMaterial(context).apply {
            minimumHeight = resources.getDimensionPixelSize(R.dimen.notify_touch_target_min)
            minimumWidth = minimumHeight
            thumbTintList = context.getColorStateList(R.color.notify_switch_thumb)
            trackTintList = context.getColorStateList(R.color.notify_switch_track)
            isChecked = tool.status == ToolRepository.STATUS_NORMAL
            isEnabled = toggleAllowed
            contentDescription = if (isChecked) "停用 ${tool.name}" else "启用 ${tool.name}"
            setOnCheckedChangeListener { _, enabled -> status(tool.id, enabled) }
            tag = "tool-toggle-${tool.id}"
        }
        header.addView(labels)
        header.addView(info, LinearLayout.LayoutParams(dp(48), dp(48)))
        header.addView(toggle, LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(8) })
        content.addView(header)
        content.addView(TextView(context).apply {
            TextViewCompat.setTextAppearance(this, com.google.android.material.R.style.TextAppearance_Material3_BodyMedium)
            text = tool.description
            maxLines = 3
            ellipsize = android.text.TextUtils.TruncateAt.END
            setPadding(0, dp(8), 0, 0)
        })

        if (tool.predecessorId != null) {
            val approval = repository.approvalFor(tool.id)
            content.addView(TextView(context).apply {
                TextViewCompat.setTextAppearance(this, com.google.android.material.R.style.TextAppearance_Material3_BodySmall)
                text = if (approval == null) getString(R.string.tools_replacement_unapproved)
                else getString(R.string.tools_replacement_approved, approval.approvedBy, approval.approvedAt)
                setPadding(0, dp(6), 0, 0)
            })
        }
        if (canReview || reviewPending != null || relearn != null || repair != null) {
            val actionRow = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = android.view.Gravity.END
                setPadding(0, dp(8), 0, 0)
            }
            if (canReview) actionRow.addView(MaterialButton(context).apply {
                setText(R.string.tools_review_action)
                setOnClickListener { review() }
            })
            reviewPending?.let { action -> actionRow.addView(MaterialButton(context).apply {
                setText(R.string.tools_pending_review_action)
                setOnClickListener { action() }
            }) }
            relearn?.let { action -> actionRow.addView(MaterialButton(context).apply {
                setText(R.string.tools_relearn_action)
                setOnClickListener { action() }
            }) }
            repair?.let { action -> actionRow.addView(MaterialButton(context).apply {
                setText(R.string.tools_repair_action)
                setOnClickListener { action() }
            }) }
            content.addView(actionRow)
        }
        card.addView(content)
        addView(card)
    }
}
