package com.example.qqaihelper.agent

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import com.example.qqaihelper.ai.LlmClient
import com.example.qqaihelper.data.AppGraph
import com.example.qqaihelper.ui.OrganizeUndoVault
import java.io.File
import kotlinx.coroutines.runBlocking
import org.json.JSONObject

/** Test-only activity in a named process for process-death recovery instrumentation. */
class OrganizerProcessBoundaryActivity : Activity() {
    @Volatile private var graph: AppGraph? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Thread {
            val operation = intent.getStringExtra(ACTION_EXTRA)
            val result = runCatching { perform(intent) }
            val token = intent.getStringExtra(TOKEN_EXTRA) ?: error("Missing fixture token")
            val pid = android.os.Process.myPid()
            if (operation == ACTION_APPLY && result.isSuccess) {
                // The test kills this process after the commit and before Activity acknowledgement.
                publish("$token.committed", JSONObject(result.getOrThrow()).put("pid", pid).toString())
            } else {
                val payload = result.getOrElse { "ERROR:${it.javaClass.simpleName}:${it.message}" }
                publish(token, JSONObject().put("pid", pid).put("result", payload).toString())
            }
            if (operation == ACTION_STAGE || operation == ACTION_APPLY) {
                try { Thread.sleep(Long.MAX_VALUE) } catch (_: InterruptedException) { }
            }
            runOnUiThread {
                setResult(if (result.isSuccess) RESULT_OK else RESULT_CANCELED, Intent()
                    .putExtra(RESULT_EXTRA, result.getOrElse { "${it.javaClass.simpleName}: ${it.message}" })
                    .putExtra(PID_EXTRA, android.os.Process.myPid()))
                finish()
            }
        }.start()
    }

    private fun publish(name: String, payload: String) {
        val temporary = File.createTempFile("organizer-signal-", ".tmp", cacheDir)
        temporary.writeText(payload)
        check(temporary.renameTo(File(cacheDir, name))) { "Cannot publish fixture signal $name" }
    }

    private fun perform(intent: Intent): String {
        val appGraph = AppGraph(this)
        graph = appGraph
        return try {
            val vault = OrganizeUndoVault(File(noBackupFilesDir, VAULT_DIR))
            when (intent.getStringExtra(ACTION_EXTRA)) {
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
            if (intent.getStringExtra(ACTION_EXTRA) == ACTION_RECOVER) appGraph.close()
        }
    }

    override fun onDestroy() {
        graph?.close()
        super.onDestroy()
    }

    companion object {
        const val ACTION_EXTRA = "fixture_action"
        const val ID_EXTRA = "transaction_id"
        const val TOKEN_EXTRA = "fixture_token"
        const val PID_EXTRA = "fixture_pid"
        const val RESULT_EXTRA = "fixture_result"
        const val ACTION_STAGE = "stage"
        const val ACTION_APPLY = "apply"
        const val ACTION_RECOVER = "recover"
        const val VAULT_DIR = "organizer-process-boundary-undo"
    }
}
