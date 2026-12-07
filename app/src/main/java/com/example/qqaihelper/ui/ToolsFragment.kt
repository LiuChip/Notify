package com.example.qqaihelper.ui

import android.os.Bundle
import android.util.Log
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.core.view.isVisible
import androidx.core.widget.TextViewCompat
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.example.qqaihelper.HomeActivity
import com.example.qqaihelper.R
import com.example.qqaihelper.tools.ToolRepository
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Read-only view of the persisted tool catalog. */
class ToolsFragment : Fragment(R.layout.fragment_tools) {
    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val appContext = requireContext().applicationContext
        val message = view.findViewById<TextView>(R.id.toolsCatalogMessage)
        val catalog = view.findViewById<LinearLayout>(R.id.toolsCatalogRows)
        viewLifecycleOwner.lifecycleScope.launch {
            val tools = try {
                withContext(Dispatchers.IO) {
                    val graph = HomeActivity.graphFor(appContext)
                    ToolRepository(graph.helper, File(appContext.noBackupFilesDir, "tools")).listByLru()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w("ToolsFragment", "Could not read tool catalog", e)
                message.setText(R.string.tools_catalog_read_error)
                message.isVisible = true
                return@launch
            }
            if (tools.isEmpty()) {
                message.setText(R.string.tools_catalog_empty)
                message.isVisible = true
            } else {
                tools.forEach { tool -> catalog.addTool(tool) }
            }
        }
    }

    private fun LinearLayout.addTool(tool: ToolRepository.Tool) {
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
        addView(row)
    }
}
