package com.example.qqaihelper.ui

import android.database.sqlite.SQLiteException
import android.view.View
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.example.qqaihelper.R
import com.example.qqaihelper.data.AppGraph
import com.example.qqaihelper.reminder.ReminderFallbackStore
import com.example.qqaihelper.reminder.ReminderRecoveryStore
import com.example.qqaihelper.reminder.ReminderRecoveryWorker
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Recovery uses the committed item, never a second submission of the model's edit. */
internal fun Fragment.bindReminderRetry(root: View, graph: AppGraph) {
    val owner = viewLifecycleOwner
    val button = root.findViewById<MaterialButton>(R.id.reminderRetry)
    var pending = emptyList<ReminderRecoveryStore.PendingItem>()
    fun render() {
        button.isVisible = pending.isNotEmpty()
        if (button.isEnabled && pending.isNotEmpty()) {
            button.text = getString(R.string.reminder_retry_count, pending.size)
        }
    }
    owner.lifecycleScope.launch {
        owner.repeatOnLifecycle(Lifecycle.State.STARTED) {
            ReminderRecoveryStore.changes.collectLatest {
                pending = withContext(Dispatchers.IO) {
                    try {
                        ReminderRecoveryStore.pendingItems(graph.helper.readableDatabase)
                    } catch (_: SQLiteException) {
                        return@withContext emptyList()
                    }
                }
                render()
            }
        }
    }

    fun retry(id: Long) {
        if (!button.isEnabled) return
        button.isEnabled = false
        button.setText(R.string.reminder_retry_pending)
        owner.lifecycleScope.launch {
            val ok = withContext(Dispatchers.IO) {
                try {
                    ReminderRecoveryWorker.drain(graph.appContextValue, graph.helper, onlyItemId = id)
                } catch (_: SQLiteException) {
                    false
                }
            }
            button.isEnabled = true
            render()
            root.findViewById<View>(R.id.reminderFallbackWarning).isVisible =
                ReminderFallbackStore(graph.appContextValue).hasInexactReminder()
            Snackbar.make(root, if (ok) R.string.reminder_retry_done else R.string.reminder_retry_failed, Snackbar.LENGTH_LONG).show()
        }
    }

    button.setOnClickListener {
        val items = pending
        if (items.size <= 1) {
            items.firstOrNull()?.let { retry(it.id) }
            return@setOnClickListener
        }
        val labels = items.map { it.title ?: getString(R.string.reminder_retry_removed, it.id) }
        val dialog = MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.reminder_retry_pick)
            .setItems(labels.toTypedArray()) { _, index -> retry(items[index].id) }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
        val observer = object : DefaultLifecycleObserver {
            override fun onDestroy(owner: LifecycleOwner) { dialog.dismiss() }
        }
        owner.lifecycle.addObserver(observer)
        dialog.setOnDismissListener { owner.lifecycle.removeObserver(observer) }
    }
}
