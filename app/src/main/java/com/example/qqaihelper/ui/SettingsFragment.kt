package com.example.qqaihelper.ui

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.addCallback
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.view.ViewCompat
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import androidx.fragment.app.Fragment
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import com.example.qqaihelper.AiOptionsActivity
import com.example.qqaihelper.BuildConfig
import com.example.qqaihelper.DraftInboxActivity
import com.example.qqaihelper.HomeActivity
import com.example.qqaihelper.LocaleHelper
import com.example.qqaihelper.LogViewerActivity
import com.example.qqaihelper.ModelServicesActivity
import com.example.qqaihelper.R
import com.example.qqaihelper.SettingsActivity
import com.example.qqaihelper.ai.ModelServices
import com.example.qqaihelper.ai.ModelSettingsViewModel
import com.example.qqaihelper.data.StorageUsage
import com.example.qqaihelper.reminder.ReminderFallbackStore
import com.example.qqaihelper.reminder.ReminderNotifier
import com.example.qqaihelper.update.NotifyUpdates
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Shared by the settings list and the actions in Quick start. */
internal enum class SettingsLink(
    val row: Int, val icon: Int, val title: Int, val keywords: Int, val target: Class<out Activity>
) {
    MODELS(R.id.modelEndpointSettingsButton, R.drawable.ic_auto_awesome,
        R.string.hub_model_endpoint, R.string.hub_model_endpoint_keys, ModelServicesActivity::class.java),
    CAPTURE(R.id.captureRulesSettingsButton, R.drawable.ic_tune,
        R.string.hub_capture_rules, R.string.hub_capture_rules_keys, RulesActivity::class.java),
    PERMISSIONS(R.id.permissionCenterButton, R.drawable.ic_security,
        R.string.hub_permission_center, R.string.hub_permission_center_keys, PermissionCenterActivity::class.java),
}

class SettingsPosition : ViewModel() {
    var query = ""
    var scroll = 0
}

class SettingsFragment : Fragment(R.layout.fragment_settings) {
    private val backup = BackupController(this)
    private val position by lazy { ViewModelProvider(requireActivity())[SettingsPosition::class.java] }
    private val groups = mutableListOf<Group>()
    private var refresh: Job? = null
    private val prefs get() = requireContext().getSharedPreferences("app_settings", Context.MODE_PRIVATE)
    private val dp get() = resources.displayMetrics.density

    private class Group(val header: TextView, val card: View, val color: Int) {
        val rows: LinearLayout = card.findViewById(R.id.settingRows)
        val entries = mutableListOf<Entry>()
    }

    private class Entry(val row: View, val divider: View, val value: TextView, val keywords: String)

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        group(R.string.hub_general, 0x3880F5)
        row(R.id.profileSettingsButton, R.drawable.ic_person,
            R.string.hub_profile, R.string.hub_profile_keys) { open(ProfileActivity::class.java) }
        row(R.id.languageSettingsButton, R.drawable.hub_language,
            R.string.hub_language, R.string.hub_language_keys) { language() }
        row(R.id.appearanceSettingsButton, R.drawable.hub_theme,
            R.string.hub_appearance, R.string.hub_appearance_keys) { appearance() }
        row(R.id.quickStartSettingsButton, R.drawable.ic_quick_start,
            R.string.guide_title, R.string.guide_keywords) { QuickStartSheet.show(childFragmentManager) }

        group(R.string.hub_services, 0x8565E7)
        row(SettingsLink.MODELS)
        row(R.id.localModelSettingsButton, R.drawable.ic_memory,
            R.string.hub_local_model, R.string.hub_local_model_keys) { open(AiOptionsActivity::class.java) }
        row(R.id.modelUsageSettingsButton, R.drawable.hub_usage,
            R.string.hub_model_usage, R.string.hub_model_usage_keys) { open(ModelUsageActivity::class.java) }

        group(R.string.hub_notifications, 0xFA8B34)
        row(SettingsLink.CAPTURE)
        row(R.id.serviceWindowSettingsButton, R.drawable.ic_history,
            R.string.hub_service_window, R.string.hub_service_window_keys) { window() }
        row(R.id.notificationHistoryButton, R.drawable.ic_receipt,
            R.string.hub_notification_history, R.string.hub_notification_history_keys) { open(NotificationHistoryActivity::class.java) }
        row(R.id.reminderPermissionSettingsButton, R.drawable.ic_home_notice,
            R.string.hub_reminder_permission, R.string.hub_reminder_permission_keys) { open(PermissionCenterActivity::class.java) }

        group(R.string.hub_access, 0x22AC90)
        row(SettingsLink.PERMISSIONS)
        row(R.id.securitySettingsButton, R.drawable.ic_home_tool_outline,
            R.string.hub_security, R.string.hub_security_keys) { open(SecuritySettingsActivity::class.java) }

        group(R.string.hub_data, 0x3685E7)
        row(R.id.draftInboxSettingsButton, R.drawable.ic_drafts,
            R.string.hub_draft_inbox, R.string.hub_draft_inbox_keys) { open(DraftInboxActivity::class.java) }
        row(R.id.recycleBinSettingsButton, R.drawable.hub_bin,
            R.string.hub_recycle_bin, R.string.hub_recycle_bin_keys) { open(RecycleBinActivity::class.java) }
        row(R.id.icalExchangeButton, R.drawable.ic_home_day,
            R.string.hub_ical_exchange, R.string.hub_ical_exchange_keys) { open(IcalendarActivity::class.java) }
        row(R.id.applicationBackupButton, R.drawable.hub_backup,
            R.string.hub_application_backup, R.string.hub_application_backup_keys) { backup.show() }
        row(R.id.legacyMemosButton, R.drawable.ic_edit,
            R.string.hub_legacy_memos, R.string.hub_legacy_memos_keys) { backup.importLegacy() }
        row(R.id.storageUsageButton, R.drawable.ic_workspace,
            R.string.hub_storage_usage, R.string.hub_storage_usage_keys) { showStorageUsage() }

        group(R.string.hub_support, 0x65758B)
        row(R.id.backgroundSettingsButton, R.drawable.hub_battery,
            R.string.hub_background, R.string.hub_background_keys) { background() }
        row(R.id.logViewerButton, R.drawable.ic_network_check,
            R.string.hub_log_viewer, R.string.hub_log_viewer_keys) { open(LogViewerActivity::class.java) }

        group(R.string.about_title, 0x3880F5)
        row(R.id.checkUpdatesButton, R.drawable.ic_check_updates,
            R.string.about_updates, R.string.about_updates_keys) { UpdateCheckDialog.show(childFragmentManager) }
        value(R.id.checkUpdatesButton, BuildConfig.VERSION_NAME)
        row(R.id.sourceCodeButton, R.drawable.ic_source_code,
            R.string.about_code, R.string.about_code_keys) { openInBrowser(NotifyUpdates.REPOSITORY) }
        value(R.id.sourceCodeButton, "GitHub")

        val input = view.findViewById<EditText>(R.id.settingsSearch)
        val clear = view.findViewById<View>(R.id.settingsSearchClear)
        val back = requireActivity().onBackPressedDispatcher.addCallback(viewLifecycleOwner, enabled = false) {
            input.text.clear()
            hideKeyboard()
        }
        input.doAfterTextChanged {
            position.query = it.toString()
            back.isEnabled = !it.isNullOrEmpty()
            clear.isVisible = back.isEnabled
            filter()
        }
        input.setOnEditorActionListener { _, _, _ -> hideKeyboard(); true }
        clear.setOnClickListener { input.text.clear() }
        input.setText(position.query)
        input.setSelection(input.length())
        if (savedInstanceState == null && position.scroll > 0) {
            view.post { view.scrollTo(0, position.scroll) }
        }
        childFragmentManager.setFragmentResultListener(AnalysisHoursSheet.RESULT, viewLifecycleOwner) { _, _ ->
            renderHours()
        }
        renderSummary()
    }

    override fun onDestroyView() {
        position.scroll = requireView().scrollY
        groups.clear()
        refresh = null
        super.onDestroyView()
    }

    private fun hideKeyboard() {
        val root = requireView()
        root.findViewById<View>(R.id.settingsGroups).requestFocus()
        requireContext().getSystemService(InputMethodManager::class.java)
            .hideSoftInputFromWindow(root.windowToken, 0)
    }

    private fun group(title: Int, color: Int) {
        val list = requireView().findViewById<LinearLayout>(R.id.settingsGroups)
        val header = TextView(requireContext()).apply {
            setText(title)
            textSize = 14f
            setTextColor(context.getColor(R.color.notify_muted))
            setPadding((8 * dp).toInt(), (20 * dp).toInt(), 0, (8 * dp).toInt())
            ViewCompat.setAccessibilityHeading(this, true)
        }
        val card = layoutInflater.inflate(R.layout.settings_block, list, false).apply {
            clipToOutline = true
        }
        list.addView(header)
        list.addView(card)
        groups.add(Group(header, card, color or 0xff000000.toInt()))
    }

    private fun row(link: SettingsLink) =
        row(link.row, link.icon, link.title, link.keywords) { open(link.target) }

    private fun row(id: Int, icon: Int, title: Int, aliases: Int, action: () -> Unit) {
        val group = groups.last()
        val divider = View(requireContext()).apply {
            setBackgroundColor(context.getColor(R.color.notify_divider))
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 1).apply {
                marginStart = (58 * dp).toInt()
            }
        }
        val row = layoutInflater.inflate(R.layout.row_settings_entry, group.rows, false)
        row.id = id
        row.findViewById<ImageView>(R.id.settingIcon).apply {
            setImageResource(icon)
            background = GradientDrawable().apply {
                setColor(group.color)
                cornerRadius = 9 * dp
            }
        }
        row.findViewById<TextView>(R.id.settingTitle).setText(title)
        val value = row.findViewById<TextView>(R.id.settingValue)
        if (id == R.id.modelEndpointSettingsButton) value.id = R.id.modelProviderSummary
        val config = resources.configuration
        if (config.fontScale > 1.15f || config.screenWidthDp < 360 ||
            id == R.id.modelEndpointSettingsButton || id == R.id.serviceWindowSettingsButton
        ) {
            row.findViewById<LinearLayout>(R.id.settingLabels).orientation = LinearLayout.VERTICAL
            value.gravity = Gravity.START
            value.setPadding(0, (3 * dp).toInt(), 0, 0)
        }
        row.setOnClickListener { hideKeyboard(); action() }
        group.rows.addView(divider)
        group.rows.addView(row)
        group.entries.add(Entry(row, divider, value, getString(title) + " " + getString(aliases)))
    }

    private fun filter() {
        val query = position.query.trim()
        groups.forEach { group ->
            var first = true
            group.entries.forEach { entry ->
                entry.row.isVisible = group.header.text.contains(query, ignoreCase = true) ||
                    entry.keywords.contains(query, ignoreCase = true) || entry.value.text.contains(query, ignoreCase = true)
                entry.divider.isVisible = !first && entry.row.isVisible
                if (entry.row.isVisible) first = false
            }
            group.header.isVisible = !first
            group.card.isVisible = !first
        }
        requireView().findViewById<View>(R.id.settingsNoMatch).isVisible = groups.none { it.card.isVisible }
    }

    private fun value(id: Int, text: String) {
        val entry = groups.asSequence().flatMap { it.entries }.first { it.row.id == id }
        entry.value.text = text
        entry.value.isVisible = text.isNotBlank()
    }

    private fun open(target: Class<out Activity>) = startActivity(Intent(requireContext(), target))

    private fun background() {
        startActivity(Intent(requireContext(), SettingsActivity::class.java)
            .putExtra(SettingsActivity.EXTRA_BACKGROUND, true))
    }

    private val modes = listOf(AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM,
        AppCompatDelegate.MODE_NIGHT_NO, AppCompatDelegate.MODE_NIGHT_YES)
    private val languages = listOf(LocaleHelper.LANG_SYSTEM, LocaleHelper.LANG_ZH, LocaleHelper.LANG_EN)
    private fun modeNames() = arrayOf(getString(R.string.hub_system), getString(R.string.hub_light), getString(R.string.hub_dark))
    private fun languageNames() = arrayOf(getString(R.string.hub_system), "简体中文", "English")
    private fun modeIndex() = modes.indexOf(prefs.getInt("appearance", modes.first())).coerceAtLeast(0)
    private fun languageIndex() = languages.indexOf(LocaleHelper.getCurrentLanguage()).coerceAtLeast(0)

    private fun language() {
        MaterialAlertDialogBuilder(requireContext()).setTitle(R.string.hub_language)
            .setSingleChoiceItems(languageNames(), languageIndex()) { dialog, i ->
                dialog.dismiss()
                // A translated list may no longer match a query in the previous language.
                requireView().findViewById<EditText>(R.id.settingsSearch).text.clear()
                LocaleHelper.setLanguage(requireContext(), languages[i])
                value(R.id.languageSettingsButton, languageNames()[i])
            }.show()
    }

    private fun appearance() {
        MaterialAlertDialogBuilder(requireContext()).setTitle(R.string.hub_appearance)
            .setSingleChoiceItems(modeNames(), modeIndex()) { dialog, i ->
                dialog.dismiss()
                prefs.edit().putInt("appearance", modes[i]).apply()
                value(R.id.appearanceSettingsButton, modeNames()[i])
                AppCompatDelegate.setDefaultNightMode(modes[i])
            }.show()
    }

    private fun window() = AnalysisHoursSheet().show(childFragmentManager, AnalysisHoursSheet.RESULT)

    private fun renderHours() {
        value(R.id.serviceWindowSettingsButton, AnalysisHoursSheet.summary(requireContext()))
        filter()
    }

    private fun renderSummary() {
        value(R.id.languageSettingsButton, languageNames()[languageIndex()])
        value(R.id.appearanceSettingsButton, modeNames()[modeIndex()])
        value(R.id.reminderPermissionSettingsButton, getString(when {
            !ReminderNotifier.canNotify(requireContext()) -> R.string.hub_missing
            ReminderFallbackStore(requireContext()).hasInexactReminder() -> R.string.hub_inexact
            else -> R.string.hub_ready
        }))
        renderHours()
    }

    override fun onResume() {
        super.onResume()
        renderSummary()
        val context = requireContext().applicationContext
        val model = ViewModelProvider(this)[ModelSettingsViewModel::class.java]
        refresh?.cancel()
        refresh = viewLifecycleOwner.lifecycleScope.launch {
            val (summary, primary) = withContext(Dispatchers.IO) {
                val status = model.summary()
                status to if (status.configured && !status.local) ModelServices(context).primary() else null
            }
            value(R.id.modelEndpointSettingsButton, when {
                !summary.configured -> getString(R.string.hub_not_set)
                summary.local -> getString(R.string.hub_local)
                primary != null -> getString(R.string.chat_service_model_label, primary.name, primary.model)
                else -> getString(R.string.hub_cloud)
            })
            val count = withContext(Dispatchers.IO) {
                HomeActivity.graphFor(context).drafts.pendingCount()
            }
            value(R.id.draftInboxSettingsButton, if (count == 0) "" else getString(R.string.hub_pending, count))
            filter()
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
