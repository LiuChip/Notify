package com.example.qqaihelper.ui

import android.net.Uri
import android.os.Bundle
import android.util.Log
import android.view.View
import android.widget.EditText
import android.widget.TextView
import androidx.core.view.isVisible
import com.example.qqaihelper.R
import com.example.qqaihelper.data.AppGraph
import com.example.qqaihelper.tools.ToolRepository
import com.google.android.material.button.MaterialButton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** A failed download keeps the editable URL. A failed document pick reuses its temporary URI grant. */
internal class ToolsImportPanel(
    private val root: View,
    private val graph: AppGraph,
    private val scope: CoroutineScope,
    state: Bundle?,
    pick: () -> Unit,
    security: () -> Unit,
    private val refresh: () -> Unit,
) {
    private val panel = root.findViewById<View>(R.id.toolsImportPanel)
    private val expand = root.findViewById<MaterialButton>(R.id.toolsImportButton)
    private val notice = root.findViewById<TextView>(R.id.toolsImportNotice)
    private val file = root.findViewById<View>(R.id.toolsImportFileButton)
    private val retry = root.findViewById<View>(R.id.toolsImportRetryFile)
    private val url = root.findViewById<View>(R.id.toolsImportUrlButton)
    private val form = root.findViewById<View>(R.id.toolsUrlForm)
    private val input = root.findViewById<EditText>(R.id.toolsUrlInput)
    private val submit = root.findViewById<View>(R.id.toolsUrlConfirm)
    private val status = root.findViewById<TextView>(R.id.toolsImportStatus)
    private var selected = state?.getString("tools.selected")?.let(Uri::parse)
    private var busy = false
    private var editing = state?.getBoolean("tools.editing") == true

    init {
        panel.isVisible = state?.getBoolean("tools.expanded") == true
        expand.setOnClickListener {
            panel.isVisible = !panel.isVisible
            render()
        }
        file.setOnClickListener { if (canImport()) pick() }
        retry.setOnClickListener { selected?.let(::importFile) }
        url.setOnClickListener {
            if (!canImport()) return@setOnClickListener
            editing = !editing
            render()
            if (editing) input.requestFocus()
        }
        submit.setOnClickListener {
            val value = input.text.toString().trim()
            val uri = Uri.parse(value)
            if (!uri.scheme.equals("https", true) || uri.host.isNullOrBlank() ||
                uri.userInfo != null || uri.fragment != null) {
                input.error = root.context.getString(R.string.tools_import_bad_url)
                input.requestFocus()
                return@setOnClickListener
            }
            runImport { graph.toolImporter.importFromUrl(value) }
        }
        root.findViewById<View>(R.id.toolsImportSecurityButton).setOnClickListener { security() }
        render()
    }

    fun save(outState: Bundle) {
        outState.putBoolean("tools.expanded", panel.isVisible)
        outState.putBoolean("tools.editing", editing)
        outState.putString("tools.selected", selected?.toString())
    }

    fun render() {
        val enabled = graph.thirdPartyToolPolicy.isEnabled()
        expand.setText(if (panel.isVisible) R.string.tools_import_collapse else R.string.tools_import_action)
        expand.setIconResource(if (panel.isVisible) 0 else R.drawable.ic_add)
        expand.isEnabled = !busy
        notice.setText(if (enabled) R.string.tools_import_enabled_notice else R.string.tools_import_disabled_notice)
        listOf(file, url, retry, submit, input).forEach { it.isEnabled = enabled && !busy }
        listOf(file, url).forEach { it.alpha = if (it.isEnabled) 1f else 0.48f }
        retry.isVisible = enabled && selected != null && !busy
        form.isVisible = enabled && editing
    }

    fun importFile(uri: Uri) {
        selected = uri
        editing = false
        panel.isVisible = true
        runImport { graph.toolImporter.importFromUri(uri) }
    }

    private fun canImport(): Boolean {
        render()
        return !busy && graph.thirdPartyToolPolicy.isEnabled()
    }

    private fun runImport(action: () -> ToolRepository.Tool) {
        if (!canImport()) return
        busy = true
        status.setText(R.string.tools_import_busy)
        status.isVisible = true
        render()
        scope.launch {
            try {
                val tool = withContext(Dispatchers.IO) { action() }
                selected = null
                editing = false
                input.text.clear()
                status.text = root.context.getString(R.string.tools_import_added_pending, tool.name)
                refresh()
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (error: Exception) {
                Log.w("ToolsFragment", "Import failed: ${error.javaClass.simpleName}")
                status.setText(R.string.tools_import_failed)
            } finally {
                busy = false
                render()
            }
        }
    }
}
