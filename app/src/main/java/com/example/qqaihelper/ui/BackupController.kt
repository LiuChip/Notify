package com.example.qqaihelper.ui

import android.net.Uri
import android.text.InputType
import android.text.format.Formatter
import android.widget.EditText
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.example.qqaihelper.DataExporter
import com.example.qqaihelper.DataImporter
import com.example.qqaihelper.HomeActivity
import com.example.qqaihelper.R
import com.example.qqaihelper.data.ApplicationBackup
import com.example.qqaihelper.data.BackupPart
import com.example.qqaihelper.data.BackupPreview
import com.example.qqaihelper.data.RestoreMode
import com.example.qqaihelper.data.ScheduleDbHelper
import com.example.qqaihelper.data.SqliteBackup
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** UI-only controller. Passwords live only for the operation, never in saved state. */
internal class BackupController(private val host: Fragment) {
    private val context get() = host.requireContext()
    private val app get() = context.applicationContext
    private fun text(id: Int, vararg args: Any) = context.getString(id, *args)
    private fun dialog() = MaterialAlertDialogBuilder(context)
    private fun toast(id: Int) = Toast.makeText(context, id, Toast.LENGTH_LONG).show()
    private val compatibility get() = text(R.string.app_backup_compatibility,
        (1..ScheduleDbHelper.DATABASE_VERSION).filter { SqliteBackup.supportsDatabaseVersion(it) }.joinToString(", "))
    private val export = host.registerForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        if (uri != null) chooseExport(uri)
    }
    private val restore = host.registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) chooseRestore(uri)
    }

    private val legacy = host.registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            val appContext = app
            host.viewLifecycleOwner.lifecycleScope.launch {
                val imported = withContext(Dispatchers.IO) { DataImporter.importLegacyMemos(appContext, uri) }
                toast(if (imported) R.string.backup_legacy_memos_success else R.string.backup_legacy_memos_failure)
            }
        }
    }

    fun importLegacy() {
        dialog().setTitle(R.string.settings_import_legacy_memos)
            .setMessage(R.string.legacy_memos_warning)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                legacy.launch(arrayOf("text/plain", "application/zip", "application/octet-stream"))
            }
            .setNegativeButton(android.R.string.cancel, null).show()
    }

    fun show() {
        dialog().setTitle(R.string.app_backup_title)
            .setMessage(compatibility + "\n\n" + text(R.string.app_backup_scope) +
                "\n\n" + text(R.string.app_backup_migration))
            .setPositiveButton(R.string.app_backup_export) { _, _ -> export.launch(DataExporter.suggestFileName()) }
            .setNeutralButton(R.string.app_backup_restore) { _, _ ->
                restore.launch(arrayOf("application/zip", "application/octet-stream"))
            }
            .setNegativeButton(android.R.string.cancel, null).show()
    }

    private fun chooseExport(uri: Uri) {
        val appContext = app
        host.viewLifecycleOwner.lifecycleScope.launch {
            val sizes = withContext(Dispatchers.IO) {
                val backup = ApplicationBackup(appContext, HomeActivity.graphFor(appContext).helper)
                listOf(BackupPart.ATTACHMENTS, BackupPart.TOOLS, BackupPart.WORKSPACES).associateWith { part ->
                    runCatching { backup.estimateFiles(setOf(part))[part] ?: 0L }.getOrNull()
                }
            }
            select(BackupPart.entries, sizes) { parts ->
                password { secret ->
                    host.viewLifecycleOwner.lifecycleScope.launch {
                        try {
                            val ok = withContext(Dispatchers.IO) { DataExporter.export(appContext, uri, parts, secret) }
                            toast(if (ok) R.string.backup_export_success else R.string.backup_export_fail)
                        } finally {
                            secret?.fill('\u0000')
                        }
                    }
                }
            }
        }
    }

    private fun select(
        available: List<BackupPart>, sizes: Map<BackupPart, Long?>, cancel: () -> Unit = {},
        action: (Set<BackupPart>) -> Unit
    ) {
        val labels = available.map { part ->
            val bytes = sizes[part]
            val size = when {
                part !in sizes -> ""
                bytes == null -> text(R.string.app_backup_missing)
                else -> " · " + Formatter.formatFileSize(context, bytes)
            }
            text(label(part)) + size
        }.toTypedArray()
        val selected = BooleanArray(available.size) { index ->
            val part = available[index]
            part !in sizes || sizes[part] != null
        }
        dialog().setTitle(R.string.app_backup_select)
            .setMultiChoiceItems(labels, selected) { dialog, index, checked ->
                selected[index] = checked
                val chatIndex = available.indexOf(BackupPart.CHATS)
                if (available[index] in setOf(BackupPart.ATTACHMENTS, BackupPart.WORKSPACES) && checked && chatIndex >= 0) {
                    selected[chatIndex] = true
                    (dialog as AlertDialog).listView.setItemChecked(chatIndex, true)
                } else if (available[index] == BackupPart.CHATS && !checked) {
                    for (dependent in listOf(BackupPart.ATTACHMENTS, BackupPart.WORKSPACES)) {
                        val child = available.indexOf(dependent)
                        if (child >= 0) {
                            selected[child] = false
                            (dialog as AlertDialog).listView.setItemChecked(child, false)
                        }
                    }
                }
            }
            .setOnCancelListener { cancel() }
            .setNegativeButton(android.R.string.cancel) { _, _ -> cancel() }
            .setPositiveButton(android.R.string.ok) { _, _ ->
                val parts = available.filterIndexed { index, _ -> selected[index] }.toSet()
                if (parts.isEmpty()) {
                    cancel()
                    toast(R.string.app_backup_empty)
                } else action(parts)
            }.show()
    }

    private fun chooseRestore(uri: Uri) {
        dialog().setTitle(R.string.app_backup_mode)
            .setItems(arrayOf(text(R.string.app_backup_merge), text(R.string.app_backup_replace))) { _, which ->
                val mode = if (which == 0) RestoreMode.MERGE else RestoreMode.REPLACE
                password { secret -> inspect(uri, mode, secret) }
            }.setNegativeButton(android.R.string.cancel, null).show()
    }

    private fun password(action: (CharArray?) -> Unit) {
        val input = EditText(context).apply {
            hint = context.getString(R.string.app_backup_password_optional)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            isSaveEnabled = false
        }
        dialog().setTitle(R.string.app_backup_password).setView(input)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                val secret = CharArray(input.length()) { input.text[it] }
                input.text.clear()
                action(secret.takeIf { it.isNotEmpty() })
            }.show()
    }

    private fun inspect(uri: Uri, mode: RestoreMode, secret: CharArray?, selection: Set<BackupPart>? = null) {
        val appContext = app
        host.viewLifecycleOwner.lifecycleScope.launch {
            try {
                val preview = withContext(Dispatchers.IO) {
                    DataImporter.previewApplicationBackup(appContext, uri, mode, secret, selection)
                }
                if (selection != null) return@launch confirm(uri, secret, preview)
                val sizes = preview.changes.filter {
                    it.part in setOf(BackupPart.TOOLS, BackupPart.ATTACHMENTS, BackupPart.WORKSPACES)
                }.associate { it.part to it.fileBytes }
                val available = preview.changes.map { it.part }
                select(available, sizes, { secret?.fill('\u0000') }) { parts ->
                    if (parts.size == available.size) confirm(uri, secret, preview)
                    else inspect(uri, mode, secret, parts)
                }
            } catch (cancel: CancellationException) {
                secret?.fill('\u0000')
                throw cancel
            } catch (_: Exception) {
                secret?.fill('\u0000')
                toast(R.string.app_backup_invalid)
            }
        }
    }

    private fun confirm(uri: Uri, secret: CharArray?, preview: BackupPreview) {
        val appContext = app
        val mode = text(if (preview.mode == RestoreMode.MERGE) R.string.app_backup_merge else R.string.app_backup_replace)
        val contents = preview.changes.joinToString("\n") { change ->
            text(R.string.app_backup_change, text(label(change.part)), change.added,
                change.replaced, change.skipped, change.conflicts, change.removed, change.fileBytes)
        }
        val encryption = text(if (preview.encrypted) R.string.app_backup_encrypted else R.string.app_backup_unencrypted)
        val message = text(R.string.app_backup_details, preview.databaseVersion, preview.archiveBytes, encryption, mode) +
            "\n" + text(R.string.app_backup_version, preview.formatVersion) + " · " + compatibility +
            "\n\n" + contents + "\n\n" + text(R.string.app_backup_scope) +
            if (preview.formatVersion == 1) "\n\n" + text(R.string.app_backup_legacy) else ""
        dialog().setTitle(R.string.app_backup_preview).setMessage(message)
            .setOnCancelListener { secret?.fill('\u0000') }
            .setNegativeButton(android.R.string.cancel) { _, _ -> secret?.fill('\u0000') }
            .setPositiveButton(R.string.app_backup_confirm) { _, _ ->
                host.viewLifecycleOwner.lifecycleScope.launch {
                    try {
                        val ok = withContext(Dispatchers.IO) {
                            DataImporter.restoreApplicationBackup(appContext, uri, preview.mode, secret, preview)
                        }
                        toast(if (ok) R.string.backup_import_success else R.string.app_backup_failed)
                        if (ok) host.requireActivity().recreate()
                    } finally {
                        secret?.fill('\u0000')
                    }
                }
            }.show()
    }

    private fun label(part: BackupPart): Int = when (part) {
        BackupPart.ITEMS -> R.string.app_backup_items
        BackupPart.DRAFTS -> R.string.app_backup_drafts
        BackupPart.PROFILES -> R.string.app_backup_profiles
        BackupPart.RULES -> R.string.app_backup_rules
        BackupPart.CHATS -> R.string.app_backup_chats
        BackupPart.ATTACHMENTS -> R.string.app_backup_attachments
        BackupPart.TOOLS -> R.string.app_backup_tools
        BackupPart.WORKSPACES -> R.string.app_backup_workspaces
    }
}
