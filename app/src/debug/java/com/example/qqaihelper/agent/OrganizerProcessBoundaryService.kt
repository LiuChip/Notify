package com.example.qqaihelper.agent

import android.app.Service
import android.content.Intent
import android.os.Binder
import com.example.qqaihelper.ai.LlmClient
import com.example.qqaihelper.data.AppGraph
import com.example.qqaihelper.ui.OrganizeUndoVault
import java.io.File
import kotlinx.coroutines.runBlocking
import org.json.JSONObject

/** Test-only bound service in a named process for process-death recovery instrumentation. */
class OrganizerProcessBoundaryService : Service() {
    override fun onBind(intent: Intent): Binder {
        Thread {
            val operation = intent.getStringExtra(ACTION_EXTRA)
            val result = runCatching { perform(intent) }
            val token = intent.getStringExtra(TOKEN_EXTRA) ?: error("Missing fixture token")
            val pid = android.os.Process.myPid()
            if (operation in setOf(ACTION_APPLY, ACTION_AGENT_CREATE) && result.isSuccess) {
                // The test kills this process after the commit and before the normal acknowledgement.
                publish("$token.committed", JSONObject(result.getOrThrow()).put("pid", pid).toString())
            } else {
                val payload = result.getOrElse { "ERROR:${it.javaClass.simpleName}:${it.message}" }
                publish(token, JSONObject().put("pid", pid).put("result", payload).toString())
            }
        }.start()
        return Binder()
    }

    private fun publish(name: String, payload: String) {
        val temporary = File(cacheDir, "${name.removeSuffix(".committed")}.tmp")
        temporary.writeText(payload)
        check(temporary.renameTo(File(cacheDir, name))) { "Cannot publish fixture signal $name" }
    }

    private fun perform(intent: Intent): String {
        val appGraph = AppGraph(this)
        activeGraph = appGraph
        return try {
            val vault = OrganizeUndoVault(File(noBackupFilesDir, VAULT_DIR))
            when (intent.getStringExtra(ACTION_EXTRA)) {
                ACTION_AGENT_CREATE -> runBlocking {
                    val now = appGraph.clock.now()
                    val suffix = fixtureSuffix(intent)
                    val sessionId = "agent-boundary-$suffix"
                    val title = "Agent recovery $suffix"
                    val runs = appGraph.agentRuns
                    val id = runs.start(sessionId, now, messageId = 1)
                    runs.checkpoint(id, AgentRunStore.Status.EXECUTING_TOOL, now, "tool=create_schedule")
                    check(runs.claimSideEffect(id, "create_schedule:$suffix", now))
                    val date = java.time.LocalDate.now().plusDays(2).toString()
                    val result = CreateScheduleTool(appGraph.decisionApplier, appGraph.clock, title)
                        .execute(JSONObject().put("title", title).put("start_date", date).put("start_time", "12:00"))
                    check(result.getString("status") == "created")
                    // Die before the tool-result checkpoint or the UI receipt.
                    JSONObject().put("id", id).put("item", result.getLong("item_id")).toString()
                }
                ACTION_AGENT_RECOVER -> runBlocking {
                    appGraph.ensureColdStart()
                    val runs = appGraph.agentRuns
                    val suffix = fixtureSuffix(intent)
                    val sessionId = "agent-boundary-$suffix"
                    val title = "Agent recovery $suffix"
                    val run = checkNotNull(runs.recoverable(sessionId))
                    val rows = appGraph.items.search(title)
                    check(rows.size == 1) { "Expected exactly one committed fixture item" }
                    val item = rows.single()
                    check(item.id.toString().isNotBlank())
                    JSONObject().put("id", run.id).put("status", run.status.name).put("item", item.id)
                        .put("claimedAgain", runs.claimSideEffect(
                            run.id, "create_schedule:$suffix", appGraph.clock.now()
                        )).put("itemCount", rows.size).toString()
                }
                ACTION_STAGE -> {
                    val store = appGraph.changeTransactions
                    val id = store.begin()
                    store.record(id, ChangeOperation.CreateEvent("Process-death staged proposal", createdAt = appGraph.isoNow()))
                    JSONObject().put("id", id).put("status", store.status(id).name).toString()
                }
                ACTION_APPLY -> runBlocking {
                    val store = appGraph.changeTransactions
                    val id = store.begin()
                    store.record(id, ChangeOperation.CreateEvent("Process-death committed proposal", createdAt = appGraph.isoNow()))
                    val preview = store.preview(id)
                    val authorization = store.confirmPreview(id, preview.snapshot)
                    vault.prepare()
                    val scripts = com.example.qqaihelper.tools.BuiltInOrganizerScripts(
                        File(noBackupFilesDir, "organizer-scripts"), assets
                    ).install().associateBy(File::getName)
                    val commit = checkNotNull(scripts["organize_commit.py"])
                    val undo = checkNotNull(scripts["organize_undo.py"])
                    val runtime = PackagedPythonRuntime(
                        File(applicationInfo.nativeLibraryDir), File(noBackupFilesDir, "python-runtime"), assets::open
                    ).open(listOf(commit, undo)) ?: throw IllegalStateException("PACKAGED_TERMUX_UNAVAILABLE")
                    val writer = PythonOrganizerWriter(commit, File(cacheDir, "organizer-requests"), runtime)
                    val request = store.preparePythonCommit(id, authorization, appGraph.isoNow())
                    vault.save(request.undo)
                    writer.execute(appGraph.databaseFile, request.payload)
                        ?: throw IllegalStateException("PACKAGED_TERMUX_COMMIT_FAILED")
                    val status = store.status(id)
                    check(status == ChangeTransactionStore.Status.APPLIED)
                    JSONObject().put("id", id).put("status", status.name).toString()
                }
                ACTION_RECOVER -> {
                    runBlocking { appGraph.ensureColdStart() }
                    val id = intent.getStringExtra(ID_EXTRA) ?: error("Missing transaction id")
                    val status = appGraph.changeTransactions.status(id)
                    val flow = appGraph.createOrganizer(object : LlmClient {
                        override suspend fun complete(system: String, user: String, timeoutMs: Long): String =
                            error("Recovery must not invoke the model")
                    }, vault)
                    val undoId = runBlocking { flow.latestUndo() }
                    val freshId = appGraph.changeTransactions.begin()
                    appGraph.changeTransactions.record(freshId, ChangeOperation.CreateEvent("Fresh proposal", createdAt = appGraph.isoNow()))
                    val freshStatus = appGraph.changeTransactions.status(freshId)
                    appGraph.changeTransactions.rollback(freshId)
                    JSONObject().put("id", id).put("status", status.name)
                        .put("undo_id", undoId).put("event_count", appGraph.events.listWithSummary().size)
                        .put("fresh_status", freshStatus.name).toString()
                }
                else -> error("Unknown process fixture action")
            }
        } finally {
            if (intent.getStringExtra(ACTION_EXTRA) in setOf(ACTION_RECOVER, ACTION_AGENT_RECOVER)) {
                appGraph.close()
                activeGraph = null
            }
        }
    }

    companion object {
        // Keep handles alive even after unbinding, until the fixture process is killed.
        @Volatile private var activeGraph: AppGraph? = null

        const val ACTION_EXTRA = "fixture_action"
        const val ID_EXTRA = "transaction_id"
        const val TOKEN_EXTRA = "fixture_token"
        const val ACTION_STAGE = "stage"
        const val ACTION_APPLY = "apply"
        const val ACTION_RECOVER = "recover"
        const val ACTION_AGENT_CREATE = "agent_create"
        const val ACTION_AGENT_RECOVER = "agent_recover"

        private fun fixtureSuffix(intent: Intent): String =
            (intent.getStringExtra(TOKEN_EXTRA) ?: error("Missing fixture token"))
                .substringAfterLast('-').takeLast(12)
        const val VAULT_DIR = "organizer-process-boundary-undo"
    }
}
