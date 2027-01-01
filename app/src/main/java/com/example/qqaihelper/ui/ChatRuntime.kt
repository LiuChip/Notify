package com.example.qqaihelper.ui

import android.app.Application
import android.os.Handler
import android.os.Looper
import androidx.annotation.MainThread
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import com.example.qqaihelper.HomeActivity
import com.example.qqaihelper.data.ConversationStore
import java.util.UUID

/**
 * The conversation outlives a tab, rotation and an activity that is stopped during a request.
 * Neither the service nor this owner retains a screen. A completed task with no UI releases
 * its store. After process death only the durable AgentRunStore checkpoints are consulted.
 */
@MainThread
internal object ChatRuntime {
    private class Host(app: Application) : ViewModelStoreOwner {
        override val viewModelStore = ViewModelStore()
        val model = ViewModelProvider(this, object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                require(modelClass == ConversationViewModel::class.java)
                val graph = HomeActivity.graphFor(app)
                return ConversationViewModel(app, ConversationStore(app), graph.decisionApplier,
                    graph.clock, graph) as T
            }
        })[ConversationViewModel::class.java]
        var screens = 0
        var task: Task? = null
    }

    private data class Task(val sessionId: String, val id: String)
    private var current: Host? = null

    private class Screen(val host: Host) : ViewModel() {
        init { host.screens++ }
        override fun onCleared() {
            host.screens--
            releaseIfIdle(host)
        }
    }

    fun viewModel(activity: FragmentActivity): ConversationViewModel =
        ViewModelProvider(activity, object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                require(modelClass == Screen::class.java)
                val host = current ?: Host(activity.application).also { current = it }
                return Screen(host) as T
            }
        })[Screen::class.java].host.model

    /** Injected test clients have their own store and never start an Android service. */
    fun begin(model: ConversationViewModel, sessionId: String, local: Boolean): String? {
        val host = current?.takeIf { it.model === model } ?: return null
        check(host.task == null)
        val id = UUID.randomUUID().toString()
        host.task = Task(sessionId, id)
        val started = ChatGenerationService.start(model.getApplication(), sessionId, id, local)
        if (!started) limited(sessionId, id)
        return id
    }

    fun active(sessionId: String, taskId: String): Boolean = current?.task == Task(sessionId, taskId)

    fun cancel(sessionId: String, taskId: String) {
        if (active(sessionId, taskId)) current?.model?.cancelGeneration()
    }

    fun limited(sessionId: String, taskId: String) {
        if (active(sessionId, taskId)) current?.model?.markBackgroundLimited()
    }

    fun finish(model: ConversationViewModel, taskId: String?) {
        val host = current ?: return
        if (taskId == null || host.model !== model || host.task?.id != taskId) return
        host.task = null
        ChatGenerationService.finish(model.getApplication(), taskId)
        // Finish the current coroutine before releasing the scope that owns it.
        if (host.screens == 0) Handler(Looper.getMainLooper()).post { releaseIfIdle(host) }
    }

    private fun releaseIfIdle(host: Host) {
        if (host.screens == 0 && host.task == null && current === host) {
            current = null
            host.viewModelStore.clear()
        }
    }
}
