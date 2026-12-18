package com.example.qqaihelper.ui

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import android.widget.Toast
import androidx.fragment.app.Fragment
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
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
            onDismiss = { viewModel.dismiss(it.id) }
        )
        view.findViewById<RecyclerView>(R.id.draftInboxList).apply {
            layoutManager = LinearLayoutManager(requireContext())
            this.adapter = adapter
        }
        viewModel.drafts.observe(viewLifecycleOwner) { entries ->
            adapter.submitList(entries)
            empty.visibility = if (entries.isEmpty()) View.VISIBLE else View.GONE
        }
        viewModel.editDraftId.observe(viewLifecycleOwner) { id ->
            if (id != null) {
                viewModel.editOpened()
                startActivity(ItemEditActivity.createDraftIntent(requireContext(), id))
            }
        }
    }

    override fun onResume() {
        super.onResume()
        viewModel.refresh()
    }
}
