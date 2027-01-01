package com.example.qqaihelper.ui

import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import android.widget.Toast
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.ViewModelProvider
import com.example.qqaihelper.AiOptionsActivity
import com.example.qqaihelper.LogViewerActivity
import com.example.qqaihelper.ModelServicesActivity
import com.example.qqaihelper.R
import com.example.qqaihelper.ai.ModelSettingsViewModel
import com.example.qqaihelper.ai.ModelServices
import com.example.qqaihelper.data.StorageUsage
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Settings hub with first-party entry points; retired legacy home screens are not linked here. */
class SettingsFragment : Fragment() {
    private val backup = BackupController(this)

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View = inflater.inflate(R.layout.fragment_settings, container, false)

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        view.findViewById<View>(R.id.permissionCenterButton).setOnClickListener {
            startActivity(Intent(requireContext(), PermissionCenterActivity::class.java))
        }
        view.findViewById<View>(R.id.securitySettingsButton).setOnClickListener {
            startActivity(Intent(requireContext(), SecuritySettingsActivity::class.java))
        }
        view.findViewById<View>(R.id.profileSettingsButton).setOnClickListener {
            startActivity(Intent(requireContext(), ProfileActivity::class.java))
        }
        view.findViewById<View>(R.id.captureRulesSettingsButton).setOnClickListener {
            startActivity(Intent(requireContext(), RulesActivity::class.java))
        }
        view.findViewById<View>(R.id.notificationHistoryButton).setOnClickListener {
            startActivity(Intent(requireContext(), NotificationHistoryActivity::class.java))
        }
        view.findViewById<View>(R.id.recycleBinSettingsButton).setOnClickListener {
            startActivity(Intent(requireContext(), RecycleBinActivity::class.java))
        }
        view.findViewById<View>(R.id.modelEndpointSettingsButton).setOnClickListener {
            startActivity(Intent(requireContext(), ModelServicesActivity::class.java))
        }
        view.findViewById<View>(R.id.localModelSettingsButton).setOnClickListener {
            startActivity(Intent(requireContext(), AiOptionsActivity::class.java))
        }
        view.findViewById<View>(R.id.modelUsageSettingsButton).setOnClickListener {
            startActivity(Intent(requireContext(), ModelUsageActivity::class.java))
        }
        view.findViewById<View>(R.id.logViewerButton).setOnClickListener {
            startActivity(Intent(requireContext(), LogViewerActivity::class.java))
        }
        view.findViewById<View>(R.id.storageUsageButton).setOnClickListener { showStorageUsage() }
        view.findViewById<View>(R.id.legacyMemosButton).setOnClickListener { backup.importLegacy() }
        view.findViewById<View>(R.id.applicationBackupButton).setOnClickListener { backup.show() }
        view.findViewById<View>(R.id.icalExchangeButton).setOnClickListener {
            startActivity(Intent(requireContext(), IcalendarActivity::class.java))
        }
        renderModelProviderSummary(view)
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
        val primary = if (summary.configured && !summary.local) ModelServices(requireContext()).primary() else null
        root.findViewById<TextView>(R.id.modelProviderSummary).text = if (primary == null) {
            getString(resource)
        } else {
            getString(R.string.chat_service_model_label, primary.name, primary.model)
        }
    }

    private fun showStorageUsage() {
        val appContext = requireContext().applicationContext
        fun format(bytes: Long): String = when {
            bytes >= 1_000_000L -> String.format(Locale.getDefault(), "%.1f MB", bytes / 1_000_000.0)
            bytes >= 1_000L -> String.format(Locale.getDefault(), "%.1f KB", bytes / 1_000.0)
            else -> "$bytes B"
        }
        viewLifecycleOwner.lifecycleScope.launch {
            val usage = withContext(Dispatchers.IO) { StorageUsage.measure(appContext) }
            if (!isAdded) return@launch
            val status = getString(if (usage.withinHardLimit) R.string.storage_usage_within_limit else R.string.storage_usage_over_limit)
            MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.storage_usage_title)
                .setMessage(getString(
                    R.string.storage_usage_details,
                    format(usage.packageBytes), format(usage.modelBytes), format(usage.dataBytes),
                    format(usage.attachmentBytes), format(usage.cacheBytes), format(usage.toolBytes), status,
                ))
                .setPositiveButton(R.string.storage_clear_expired_cache) { _, _ ->
                    lifecycleScope.launch {
                        val after = withContext(Dispatchers.IO) { StorageUsage.clearExpiredCache(appContext) }
                        if (isAdded) android.widget.Toast.makeText(
                            requireContext(), getString(R.string.storage_cache_cleared, format(after.appBytes)),
                            android.widget.Toast.LENGTH_LONG,
                        ).show()
                    }
                }
                .setNegativeButton(R.string.action_close, null)
                .show()
        }
    }
}
