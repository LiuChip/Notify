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

        fun showMessage(resource: Int) {
            message.setText(resource)
            message.isVisible = true
        }

        fun review(tool: ToolRepository.Tool, button: View) {
            if (reviewing) return
            reviewing = true
            scope.launch {
                val review = try {
                    withContext(Dispatchers.IO) { repository.reviewReplacement(tool.id) }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    reviewing = false
                    showMessage(R.string.tools_review_unavailable)
                    return@launch
                }
                var confirming = false
                reviewDialog = showReplacementReview(review) {
                    confirming = true
                    scope.launch {
                        try {
                            withContext(Dispatchers.IO) {
                                repository.approveReviewedReplacement(
                                    review, "local-device-user", Instant.ofEpochMilli(graph.clock.now()).toString(),
                                )
                            }
                            button.isVisible = false
                            showMessage(R.string.tools_review_success)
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

        scope.launch {
            val tools = try {
                withContext(Dispatchers.IO) { repository.listByLru() }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w("ToolsFragment", "Could not read tool catalog", e)
                showMessage(R.string.tools_catalog_read_error)
                return@launch
            }
            if (tools.isEmpty()) {
                showMessage(R.string.tools_catalog_empty)
            } else {
                tools.forEach { tool -> catalog.addTool(tool, ::review) }
            }
        }
    }

    private fun showReplacementReview(review: ToolRepository.ReplacementReview, confirm: () -> Unit): AlertDialog {
        val context = requireContext()
        val content = TextView(context).apply {
            // Plain text, with script lines preserved for review.
            typeface = Typeface.MONOSPACE
            val spacing = resources.getDimensionPixelSize(R.dimen.tools_catalog_spacing)
            setPadding(spacing, spacing, spacing, spacing)
            text = getString(
                R.string.tools_review_details,
                review.predecessor.name,
                review.candidate.extensions.joinToString(", ") { ".$it" },
                review.predecessor.description,
                review.candidate.description,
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

    private fun LinearLayout.addTool(tool: ToolRepository.Tool, review: (ToolRepository.Tool, View) -> Unit) {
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
        if (tool.status == ToolRepository.STATUS_PENDING && tool.predecessorId != null) {
            row.addView(MaterialButton(context).apply {
                setText(R.string.tools_review_action)
                setOnClickListener { review(tool, it) }
            })
        }
        addView(row)
    }
}
