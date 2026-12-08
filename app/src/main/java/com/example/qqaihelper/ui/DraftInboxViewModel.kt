package com.example.qqaihelper.ui

import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.qqaihelper.data.DraftEntry
import com.example.qqaihelper.data.DraftRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Pending drafts can be reviewed, but accepting only records review; it never applies a proposal. */
class DraftInboxViewModel(private val repository: DraftRepository) : ViewModel() {
    private val _drafts = MutableLiveData<List<DraftEntry>>(emptyList())
    val drafts: LiveData<List<DraftEntry>> = _drafts

    fun refresh() {
        viewModelScope.launch {
            _drafts.value = withContext(Dispatchers.IO) { repository.listPending() }
        }
    }

    fun accept(id: Long) = markReviewed(id, "approved")

    fun dismiss(id: Long) = markReviewed(id, "rejected")

    private fun markReviewed(id: Long, status: String) {
        viewModelScope.launch {
            withContext(Dispatchers.IO) { repository.updateStatus(id, status) }
            refresh()
        }
    }
}
