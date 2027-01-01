package com.example.qqaihelper.ui

import android.database.sqlite.SQLiteException
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.qqaihelper.data.DraftEntry
import com.example.qqaihelper.data.DraftRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class DraftInboxViewModel(private val repository: DraftRepository) : ViewModel() {
    private val _drafts = MutableLiveData<List<DraftEntry>>()
    private var refreshJob: Job? = null
    private val _loadFailed = MutableLiveData(false)
    val loadFailed: LiveData<Boolean> = _loadFailed
    private val _dismissFailed = MutableLiveData(false)
    val dismissFailed: LiveData<Boolean> = _dismissFailed
    val drafts: LiveData<List<DraftEntry>> = _drafts
    private val pendingEdit = MutableLiveData<Long?>()
    val editDraftId: LiveData<Long?> = pendingEdit

    fun refresh() {
        refreshJob?.cancel()
        refreshJob = viewModelScope.launch {
            try {
                val entries = withContext(Dispatchers.IO) { repository.listPending() }
                _loadFailed.value = false
                _drafts.value = entries
            } catch (_: SQLiteException) {
                _loadFailed.value = true
            }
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
            try {
                withContext(Dispatchers.IO) { repository.rejectPending(id) }
            } catch (_: SQLiteException) {
                _dismissFailed.value = true
            }
            refresh()
        }
    }

    fun dismissFailureShown() {
        _dismissFailed.value = false
    }
}
