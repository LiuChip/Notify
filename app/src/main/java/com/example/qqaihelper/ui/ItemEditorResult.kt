package com.example.qqaihelper.ui

import android.app.Activity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.example.qqaihelper.R
import com.example.qqaihelper.data.AppGraph
import com.example.qqaihelper.reminder.ReminderScheduler
import com.google.android.material.snackbar.Snackbar
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Keep undo actions attached to the view that opened the editor. */
internal fun Fragment.registerItemEditor(graph: () -> AppGraph, reload: () -> Unit) =
    registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode != Activity.RESULT_OK) return@registerForActivityResult
        val extras = result.data ?: return@registerForActivityResult
        val moved = extras.hasExtra(ItemEditActivity.EXTRA_MOVED_FROM) && extras.hasExtra(ItemEditActivity.EXTRA_MOVED_TO)
        val id = extras.getLongExtra(
            if (moved) ItemEditActivity.EXTRA_ITEM_ID else ItemEditActivity.EXTRA_DELETED_ITEM_ID, 0L,
        )
        if (id <= 0L) return@registerForActivityResult
        val root = view ?: return@registerForActivityResult
        val owner = viewLifecycleOwner
        val data = graph()
        fun message(text: Int) = Snackbar.make(root, text, Snackbar.LENGTH_LONG)
            .setAnchorView(requireActivity().findViewById<android.view.View>(R.id.bottomNav))
        val bar = message(if (moved) R.string.event_move_complete else R.string.schedule_item_deleted)
            .setAction(if (moved) R.string.event_undo_move else R.string.schedule_undo_delete) {
                owner.lifecycleScope.launch {
                    val feedback = withContext(Dispatchers.IO) {
                        if (moved) {
                            val from = extras.getLongExtra(ItemEditActivity.EXTRA_MOVED_FROM, 0L).takeIf { it > 0L }
                            val to = extras.getLongExtra(ItemEditActivity.EXTRA_MOVED_TO, 0L).takeIf { it > 0L }
                            val move = runCatching { data.events.undoMove(mapOf(id to from), to, data.clock.now()) }
                                .getOrNull() ?: return@withContext R.string.event_undo_conflict
                            return@withContext if (data.reconcileMovedItems(move.reminderItemIds)) {
                                R.string.event_undo_confirmed
                            } else R.string.event_edit_reminder_warning
                        }
                        val restored = runCatching { data.recycleBin.restore(id, data.clock.now()) }.getOrDefault(false)
                        when {
                            !restored -> R.string.schedule_delete_undo_failed
                            runCatching { ReminderScheduler(data.appContextValue).reconcile(id) }.isFailure ->
                                R.string.recycle_bin_restore_reminder_pending
                            else -> R.string.schedule_delete_undo_done
                        }
                    }
                    reload()
                    if (view === root) message(feedback).show()
                }
            }
        val observer = object : androidx.lifecycle.DefaultLifecycleObserver {
            override fun onDestroy(owner: androidx.lifecycle.LifecycleOwner) = bar.dismiss()
        }
        owner.lifecycle.addObserver(observer)
        bar.addCallback(object : Snackbar.Callback() {
            override fun onDismissed(transientBottomBar: Snackbar?, event: Int) {
                owner.lifecycle.removeObserver(observer)
            }
        })
        bar.show()
    }
