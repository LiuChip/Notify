package com.example.qqaihelper.ui

import android.app.Dialog
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.core.view.isVisible
import androidx.fragment.app.DialogFragment
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentManager
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.viewModelScope
import com.example.qqaihelper.BuildConfig
import com.example.qqaihelper.R
import com.example.qqaihelper.update.NotifyUpdate
import com.example.qqaihelper.update.NotifyUpdates
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.async
import kotlinx.coroutines.launch

/** A single request survives rotation and is cancelled when the dialog is dismissed. */
internal class UpdateCheckModel : ViewModel() {
    val result = viewModelScope.async { NotifyUpdates.check(BuildConfig.VERSION_NAME) }
}

class UpdateCheckDialog : DialogFragment() {
    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
        val request = ViewModelProvider(this)[UpdateCheckModel::class.java].result
        val dialog = MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.about_updates)
            .setMessage(R.string.about_checking)
            .setNegativeButton(R.string.dialog_cancel, null)
            .setPositiveButton(R.string.about_releases, null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).isVisible = false
            lifecycleScope.launch {
                val result = request.await()
                if (dialog.isShowing) render(dialog, result)
            }
        }
        return dialog
    }

    private fun render(dialog: AlertDialog, result: NotifyUpdate) {
        val link = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
        dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setText(R.string.action_close)
        val url = when (result) {
            is NotifyUpdate.Available -> {
                dialog.setTitle(getString(R.string.about_new_version, result.version))
                dialog.setMessage(getString(R.string.about_release_note, BuildConfig.VERSION_NAME))
                link.setText(R.string.about_open_release)
                result.url
            }
            NotifyUpdate.Current -> {
                dialog.setTitle(R.string.about_up_to_date)
                dialog.setMessage(getString(R.string.about_installed, BuildConfig.VERSION_NAME))
                null
            }
            NotifyUpdate.Empty -> {
                dialog.setMessage(getString(R.string.about_empty))
                null
            }
            NotifyUpdate.Failure -> {
                dialog.setMessage(getString(R.string.about_failure))
                NotifyUpdates.RELEASES
            }
        }
        link.isVisible = url != null
        if (url != null) link.setOnClickListener {
            openInBrowser(url)
            dismiss()
        }
    }

    companion object {
        private const val TAG = "check_updates"

        fun show(manager: FragmentManager) {
            if (!manager.isStateSaved && manager.findFragmentByTag(TAG) == null) {
                UpdateCheckDialog().showNow(manager, TAG)
            }
        }
    }
}

internal fun Fragment.openInBrowser(url: String) {
    val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).addCategory(Intent.CATEGORY_BROWSABLE)
    // Prefer a browser even when another app handles links to github.com.
    fun launch(): Boolean = try {
        startActivity(intent)
        true
    } catch (_: ActivityNotFoundException) {
        false
    } catch (_: SecurityException) {
        false
    }
    intent.selector = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_APP_BROWSER)
    if (launch()) return
    intent.selector = null
    if (!launch()) Toast.makeText(requireContext(), R.string.about_browser_failure, Toast.LENGTH_SHORT).show()
}
