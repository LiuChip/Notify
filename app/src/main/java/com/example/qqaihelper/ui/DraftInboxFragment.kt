package com.example.qqaihelper.ui

import android.database.sqlite.SQLiteException
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import android.widget.Toast
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import com.example.qqaihelper.data.Action
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.example.qqaihelper.HomeActivity
import com.example.qqaihelper.R

class DraftInboxFragment : Fragment() {
    private val viewModel: DraftInboxViewModel by lazy {
        val graph = HomeActivity.graphFor(requireContext())
        ViewModelProvider(this, object : ViewModelProvider.Factory {
            override fun <T : ViewModel> create(modelClass: Class<T>): T =
                DraftInboxViewModel(graph.drafts) as T
        })[DraftInboxViewModel::class.java]
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, state: Bundle?): View =
        inflater.inflate(R.layout.fragment_draft_inbox, container, false)

    override fun onViewCreated(view: View, state: Bundle?) {
        val empty = view.findViewById<TextView>(R.id.draftInboxEmpty)
        val adapter = DraftInboxAdapter(
            onAccept = {
                if (!viewModel.accept(it.id)) {
                    Toast.makeText(requireContext(), R.string.draft_proposal_invalid, Toast.LENGTH_LONG).show()
                }
            },
            onDismiss = { draft ->
                MaterialAlertDialogBuilder(requireContext())
                    .setTitle(R.string.data_draft_confirm)
                    .setMessage(R.string.data_draft_confirm_body)
                    .setNegativeButton(android.R.string.cancel, null)
                    .setPositiveButton(R.string.draft_dismiss) { _, _ -> viewModel.dismiss(draft.id) }
                    .show()
            }
        )
        val list = view.findViewById<RecyclerView>(R.id.draftInboxList).apply {
            layoutManager = LinearLayoutManager(requireContext())
            this.adapter = adapter
        }
        val retry = view.findViewById<View>(R.id.draftInboxRetry)
        retry.setOnClickListener { viewModel.refresh() }
        fun showState() {
            val failed = viewModel.loadFailed.value == true
            empty.isVisible = failed || viewModel.drafts.value?.isEmpty() == true
            empty.setText(if (failed) R.string.data_read_error else R.string.draft_inbox_empty)
            list.isVisible = !empty.isVisible
            retry.isVisible = failed
        }
        viewModel.drafts.observe(viewLifecycleOwner) { entries ->
            adapter.submitList(entries)
            showState()
        }
        viewModel.loadFailed.observe(viewLifecycleOwner) { showState() }
        viewModel.dismissFailed.observe(viewLifecycleOwner) { failed ->
            if (failed) {
                Toast.makeText(requireContext(), R.string.data_save_error, Toast.LENGTH_LONG).show()
                viewModel.dismissFailureShown()
            }
        }
        viewModel.editDraftId.observe(viewLifecycleOwner) { id ->
            if (id != null) {
                viewModel.editOpened()
                val proposed = viewModel.drafts.value?.find { it.id == id }?.editableDecision()
                if (proposed?.action == Action.UPDATE && proposed.changeKind != null) chooseTarget(id)
                else startActivity(ItemEditActivity.createDraftIntent(requireContext(), id))
            }
        }
    }

    private fun chooseTarget(id: Long) {
        val graph = HomeActivity.graphFor(requireContext())
        viewLifecycleOwner.lifecycleScope.launch {
            val items = try {
                withContext(Dispatchers.IO) { graph.items.queryEffective(graph.clock.now()) }
            } catch (_: SQLiteException) {
                Toast.makeText(requireContext(), R.string.data_read_error, Toast.LENGTH_LONG).show()
                return@launch
            }
            if (items.isEmpty()) {
                Toast.makeText(requireContext(), R.string.item_edit_unavailable, Toast.LENGTH_LONG).show()
                return@launch
            }
            val labels = items.map { item ->
                val due = item.dueAt?.let { formatDataTime(it, resources.configuration.locales[0]) }
                listOfNotNull(item.title, due, item.sourceApp, item.sourceSender).joinToString(" · ")
            }
            MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.item_edit_choose_target)
                .setItems(labels.toTypedArray()) { _, index ->
                    startActivity(ItemEditActivity.createDraftIntent(requireContext(), id, items[index].id))
                }.setNegativeButton(android.R.string.cancel, null).show()
        }
    }

    override fun onResume() {
        super.onResume()
        viewModel.refresh()
    }
}
