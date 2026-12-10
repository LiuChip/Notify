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

class DraftInboxViewModel(private val repository: DraftRepository) : ViewModel() {
    private val _drafts = MutableLiveData<List<DraftEntry>>(emptyList())
    val drafts: LiveData<List<DraftEntry>> = _drafts
    private val pendingEdit = MutableLiveData<Long?>()
    val editDraftId: LiveData<Long?> = pendingEdit

    fun refresh() {
        viewModelScope.launch {
            _drafts.value = withContext(Dispatchers.IO) { repository.listPending() }
        }
    }

    fun accept(id: Long): Boolean {
        val entry = drafts.value?.firstOrNull { it.id == id } ?: return false
        if (entry.editableDecision() == null) return false
        pendingEdit.value = id
        return true
    }

    fun editOpened() {
        pendingEdit.value = null
    }

    fun dismiss(id: Long) {
        viewModelScope.launch {
            withContext(Dispatchers.IO) { repository.rejectPending(id) }
            refresh()
        }
    }
}
