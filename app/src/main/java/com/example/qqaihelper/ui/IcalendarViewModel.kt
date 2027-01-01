package com.example.qqaihelper.ui

import android.app.Application
import android.net.Uri
import android.provider.OpenableColumns
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.viewModelScope
import com.example.qqaihelper.HomeActivity
import com.example.qqaihelper.R
import com.example.qqaihelper.data.IcalendarRepository
import com.example.qqaihelper.data.IcalendarRepository.State
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Keep file contents and selections in memory across configuration changes, never in saved state. */
internal class IcalendarViewModel(application: Application) : AndroidViewModel(application) {
    private val resolver = application.contentResolver
    private val repository by lazy {
        val graph = HomeActivity.graphFor(application)
        IcalendarRepository(graph.helper, graph.clock)
    }

    data class Screen(
        val preview: IcalendarRepository.Preview? = null,
        val fileName: String? = null,
        val retrySource: Uri? = null,
        val busy: Boolean = false,
        val stale: Boolean = false,
        val message: Int? = null,
        val counts: List<Int> = emptyList(),
        val exportFailed: Boolean = false,
        val exportedUri: Uri? = null
    )

    private val snapshots = MutableLiveData(Screen())
    val screens: LiveData<Screen> = snapshots
    private var screen: Screen
        get() = checkNotNull(snapshots.value)
        set(value) { snapshots.value = value }

    private var source: Uri? = null
    private var export: IcalendarRepository.Export? = null
    private var requestDestination = false
    private val selection = mutableSetOf<Int>()
    val selected: Set<Int> get() = selection

    fun select(index: Int, checked: Boolean) {
        if (screen.busy) return
        val row = screen.preview?.rows?.getOrNull(index) ?: return
        if (checked && row.state != State.DUPLICATE) selection.add(index) else selection.remove(index)
    }

    fun inspect(uri: Uri) {
        runOperation(
            work = {
                val preview = requireNotNull(resolver.openInputStream(uri)).use { repository.preview(it) }
                val name = runCatching {
                    resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
                        if (it.moveToFirst()) it.getString(0) else null
                    }
                }.getOrNull()
                preview to name
            },
            failed = {
                screen.copy(retrySource = uri, message = if (screen.preview == null) R.string.ical_invalid
                    else R.string.data_calendar_kept)
            }
        ) { (preview, name) ->
            // Rechecking the same file must not silently reselect a previously unchecked event.
            val previous = screen.preview?.takeIf { source == uri }
            val checkedEvents = previous?.let { old ->
                selection.associate { old.rows[it].event to old.rows[it].state }
            }
            source = uri
            selection.clear()
            preview.rows.forEachIndexed { index, row ->
                val keep = when {
                    checkedEvents == null -> row.state == State.NEW
                    row.state == State.DUPLICATE -> false
                    row.state == State.CONFLICT -> checkedEvents[row.event] == State.CONFLICT
                    else -> row.event in checkedEvents
                }
                if (keep) selection.add(index)
            }
            screen.copy(preview = preview, fileName = name, retrySource = null, stale = false)
        }
    }

    fun commit() {
        val preview = screen.preview ?: return
        val accepted = selection.toSet()
        if (accepted.isEmpty() || screen.stale) return
        runOperation(
            work = { repository.commit(preview, accepted) },
            failed = { error ->
                if (error is IcalendarRepository.Changed) {
                    screen.copy(retrySource = source, stale = true, message = R.string.data_calendar_refresh)
                } else screen.copy(message = R.string.data_calendar_import_failed)
            }
        ) { imported ->
            selection.clear()
            source = null
            screen.copy(preview = null, fileName = null, retrySource = null,
                message = R.string.ical_imported, counts = listOf(imported.size))
        }
    }

    fun prepareExport() {
        runOperation(work = { repository.export() }) { result ->
            if (result.count == 0 && result.skipped == 0) screen.copy(message = R.string.ical_empty)
            else {
                export = result
                requestDestination = true
                screen.copy(exportFailed = false)
            }
        }
    }

    fun consumeDestinationRequest(): Boolean = requestDestination.also { requestDestination = false }

    fun write(uri: Uri?) {
        if (uri == null) {
            if (!screen.exportFailed) export = null
            return
        }
        val pending = export
        if (pending == null) {
            screen = screen.copy(message = R.string.data_calendar_export_expired)
            return
        }
        runOperation(
            work = {
                requireNotNull(resolver.openOutputStream(uri, "wt")).bufferedWriter(Charsets.UTF_8).use {
                    it.write(pending.body)
                }
            },
            failed = { screen.copy(message = R.string.data_calendar_export_failed, exportFailed = true) }
        ) {
            export = null
            screen.copy(message = R.string.ical_export_summary, counts = listOf(pending.count, pending.skipped),
                exportFailed = false, exportedUri = uri)
        }
    }

    private fun <T> runOperation(
        work: () -> T,
        failed: (Exception) -> Screen = { screen.copy(message = R.string.ical_invalid) },
        done: (T) -> Screen
    ) {
        if (screen.busy) return
        screen = screen.copy(busy = true, message = null, counts = emptyList())
        viewModelScope.launch {
            val result = try {
                withContext(Dispatchers.IO) { work() }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                screen = failed(failure).copy(busy = false)
                return@launch
            }
            screen = done(result).copy(busy = false)
        }
    }
}
