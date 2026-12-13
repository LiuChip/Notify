package com.example.qqaihelper.ui

import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.fragment.app.Fragment
import androidx.lifecycle.ViewModelProvider
import android.widget.TextView
import com.example.qqaihelper.ai.ModelSettingsViewModel
import com.example.qqaihelper.AiOptionsActivity
import com.example.qqaihelper.LogViewerActivity
import com.example.qqaihelper.MainActivity
import com.example.qqaihelper.R
import com.example.qqaihelper.ui.RulesActivity
import com.example.qqaihelper.SettingsActivity

/** Settings hub for current security, profile, model-provider and legacy configuration screens. */
class SettingsFragment : Fragment() {

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View = inflater.inflate(R.layout.fragment_settings, container, false)

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        view.findViewById<View>(R.id.securitySettingsButton).setOnClickListener {
            startActivity(Intent(requireContext(), SecuritySettingsActivity::class.java))
        }
        view.findViewById<View>(R.id.profileSettingsButton).setOnClickListener {
            startActivity(Intent(requireContext(), ProfileActivity::class.java))
        }
        view.findViewById<View>(R.id.captureRulesSettingsButton).setOnClickListener {
            startActivity(Intent(requireContext(), RulesActivity::class.java))
        }
        view.findViewById<View>(R.id.legacyMainActivityButton).setOnClickListener {
            startActivity(Intent(requireContext(), MainActivity::class.java))
        }
        view.findViewById<View>(R.id.legacySettingsButton).setOnClickListener {
            startActivity(Intent(requireContext(), SettingsActivity::class.java))
        }
        view.findViewById<View>(R.id.modelProviderSettingsButton).setOnClickListener {
            startActivity(Intent(requireContext(), AiOptionsActivity::class.java))
        }
        renderModelProviderSummary(view)
        view.findViewById<View>(R.id.legacyLogViewerButton).setOnClickListener {
            startActivity(Intent(requireContext(), LogViewerActivity::class.java))
        }
    }
    override fun onResume() {
        super.onResume()
        view?.let(::renderModelProviderSummary)
    }

    private fun renderModelProviderSummary(root: View) {
        val summary = ViewModelProvider(this)[ModelSettingsViewModel::class.java].summary()
        val resource = when {
            summary.local && summary.configured -> R.string.model_provider_local_ready
            summary.local -> R.string.model_provider_local_unconfigured
            summary.configured -> R.string.model_provider_cloud_ready
            else -> R.string.model_provider_cloud_unconfigured
        }
        root.findViewById<TextView>(R.id.modelProviderSummary).setText(resource)
    }
}
