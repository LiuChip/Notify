package com.example.qqaihelper.ui

import android.graphics.Typeface
import android.os.Bundle
import android.util.Log
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.core.view.ViewCompat
import androidx.core.view.isVisible
import androidx.core.widget.TextViewCompat
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.example.qqaihelper.HomeActivity
import com.example.qqaihelper.R
import com.example.qqaihelper.tools.ToolRepository
import com.google.android.material.button.MaterialButton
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

    override fun onDestroyView() {
        reviewDialog?.dismiss()
        reviewDialog = null
        super.onDestroyView()
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val appContext = requireContext().applicationContext
        val message = view.findViewById<TextView>(R.id.toolsCatalogMessage)
        val catalog = view.findViewById<LinearLayout>(R.id.toolsCatalogRows)
        val scope = viewLifecycleOwner.lifecycleScope
        val graph = HomeActivity.graphFor(appContext)
        val repository = ToolRepository(graph.helper, File(appContext.noBackupFilesDir, "tools"))
        var reviewing = false
        lateinit var refresh: () -> Unit
        lateinit var review: (ToolRepository.Tool) -> Unit

        fun showMessage(resource: Int) {
            message.setText(resource)
            message.isVisible = true
        }

        refresh = {
            scope.launch {
                val rows = try {
                    withContext(Dispatchers.IO) {
                        repository.listByLru().map { tool -> tool to repository.canReviewReplacement(tool) }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w("ToolsFragment", "Could not read tool catalog", e)
                    showMessage(R.string.tools_catalog_read_error)
                    return@launch
                }
                catalog.removeAllViews()
                if (rows.isEmpty()) showMessage(R.string.tools_catalog_empty)
                else {
                    message.isVisible = false
                    rows.forEach { (tool, canReview) ->
                        catalog.addTool(tool, repository, canReview, { review(tool) }) { id, enabled ->
                            scope.launch {
                                try {
                                    withContext(Dispatchers.IO) {
                                        repository.setStatus(id, if (enabled) ToolRepository.STATUS_NORMAL else ToolRepository.STATUS_STALE)
                                    }
                                    showMessage(if (enabled) R.string.tools_status_enabled else R.string.tools_status_disabled)
                                    refresh()
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (_: Exception) {
                                    showMessage(R.string.tools_status_failed)
                                }
                            }
                        }
                    }
                }
            }
        }

        review = { tool ->
            if (!reviewing) {
                reviewing = true
                scope.launch {
                    val result = try {
                        withContext(Dispatchers.IO) { repository.reviewReplacement(tool.id) }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        reviewing = false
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
                                reviewing = false
                            }
                        }
                    }.also { dialog ->
                        dialog.setOnDismissListener {
                            reviewDialog = null
                            if (!confirming) reviewing = false
                        }
                    }
                }
            }
        }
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
                review.source)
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
        status: (Long, Boolean) -> Unit,
    ) {
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            val spacing = resources.getDimensionPixelSize(R.dimen.tools_catalog_spacing)
            setPadding(0, spacing, 0, spacing)
        }
        row.addView(TextView(context).apply {
            TextViewCompat.setTextAppearance(this, com.google.android.material.R.style.TextAppearance_Material3_TitleMedium)
            text = tool.name
            ViewCompat.setAccessibilityHeading(this, true)
        })
        row.addView(TextView(context).apply {
            TextViewCompat.setTextAppearance(this, com.google.android.material.R.style.TextAppearance_Material3_BodySmall)
            text = tool.extensions.joinToString(", ") { ".$it" }
        })
        row.addView(TextView(context).apply {
            TextViewCompat.setTextAppearance(this, com.google.android.material.R.style.TextAppearance_Material3_BodyMedium)
            text = tool.description
        })
        if (tool.predecessorId != null) {
            val approval = repository.approvalFor(tool.id)
            row.addView(TextView(context).apply {
                TextViewCompat.setTextAppearance(this, com.google.android.material.R.style.TextAppearance_Material3_BodySmall)
                text = if (approval == null) getString(R.string.tools_replacement_unapproved)
                else getString(R.string.tools_replacement_approved, approval.approvedBy, approval.approvedAt)
            })
        }
        if (canReview) {
            row.addView(MaterialButton(context).apply { setText(R.string.tools_review_action); setOnClickListener { review() } })
        }
        if (tool.status == ToolRepository.STATUS_NORMAL && !tool.builtin) {
            row.addView(MaterialButton(context).apply { setText(R.string.tools_status_disable_action); setOnClickListener { status(tool.id, false) } })
        } else if (tool.status == ToolRepository.STATUS_STALE && !tool.builtin &&
            repository.canEnable(tool.id)) {
            row.addView(MaterialButton(context).apply { setText(R.string.tools_status_enable_action); setOnClickListener { status(tool.id, true) } })
        }
        addView(row)
    }
}
