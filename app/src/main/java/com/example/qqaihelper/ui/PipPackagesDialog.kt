package com.example.qqaihelper.ui

import android.app.Dialog
import android.os.Bundle
import android.view.View
import android.widget.EditText
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.core.view.isVisible
import androidx.fragment.app.DialogFragment
import androidx.lifecycle.lifecycleScope
import com.example.qqaihelper.HomeActivity
import com.example.qqaihelper.R
import com.example.qqaihelper.agent.PipRequest
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/** Manual package management is independent of permission to let a model request an install. */
class PipPackagesDialog : DialogFragment() {
    private var confirmation: AlertDialog? = null

    override fun onDestroyView() {
        confirmation?.dismiss()
        confirmation = null
        super.onDestroyView()
    }

    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
        val packages = HomeActivity.graphFor(requireContext()).pipPackages
        val dialog = ToolsPage(requireContext(), getString(R.string.pip_title))
        val content = layoutInflater.inflate(R.layout.dialog_python_packages, dialog.body, false)
        dialog.body.addView(content)
        val input = content.findViewById<EditText>(R.id.pipRequirement)
        val status = content.findViewById<TextView>(R.id.pipStatus)
        val versions = content.findViewById<TextView>(R.id.pipVersions)
        dialog.setOnShowListener {
            val install = content.findViewById<View>(R.id.toolsInstall)
            val clear = content.findViewById<View>(R.id.toolsClear)
            fun refresh(action: suspend () -> String = { "" }) {
                clear.isEnabled = false
                install.isEnabled = false
                input.isEnabled = false
                lifecycleScope.launch {
                    try {
                        status.text = action()
                        status.isVisible = status.text.isNotEmpty()
                        val items = packages.installed()
                        versions.text = items.map { (name, version) -> "$name==$version" }
                            .joinToString("\n").ifBlank { getString(R.string.pip_empty) }
                        clear.isVisible = items.isNotEmpty()
                        clear.isEnabled = true
                    } catch (cancel: CancellationException) {
                        throw cancel
                    } catch (_: Exception) {
                        status.isVisible = true
                        status.setText(R.string.pip_error)
                        clear.isEnabled = true
                    } finally {
                        install.isEnabled = true
                        input.isEnabled = true
                    }
                }
            }
            fun confirm(message: String, button: Int, action: suspend () -> String) {
                confirmation = MaterialAlertDialogBuilder(requireContext())
                    .setMessage(message)
                    .setNegativeButton(android.R.string.cancel, null)
                    .setPositiveButton(button) { _, _ -> refresh(action) }.show()
            }
            install.setOnClickListener {
                val text = input.text.toString().trim()
                val request = try {
                    PipRequest.fromCommand(text) ?: PipRequest.parse(text)
                } catch (_: IllegalArgumentException) {
                    input.error = getString(R.string.pip_invalid)
                    return@setOnClickListener
                }
                confirm(getString(R.string.pip_warning, request.command), R.string.pip_install) {
                    status.isVisible = true
                    status.setText(R.string.pip_busy)
                    val result = packages.install(request)
                    if (result.getString("status") == "ok") {
                        input.text.clear()
                        getString(if (result.getBoolean("changed")) R.string.pip_done else R.string.pip_satisfied)
                    } else result.getString("message")
                }
            }
            clear.setOnClickListener {
                confirm(getString(R.string.pip_reset_warning), R.string.pip_clear) { packages.clear(); "" }
            }
            refresh()
        }
        return dialog
    }
}
