package com.example.qqaihelper.spike

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.work.Configuration
import androidx.work.CoroutineWorker
import androidx.work.ListenableWorker
import androidx.work.WorkerFactory
import androidx.work.WorkerParameters
import androidx.work.testing.WorkManagerTestInitHelper
import com.example.qqaihelper.data.MaintenanceWorker
import com.example.qqaihelper.agent.ChangeTransactionStore
import com.example.qqaihelper.agent.PythonCreateEventTool
import com.example.qqaihelper.ai.LlmClient
import com.example.qqaihelper.ui.OrganizeController
import com.example.qqaihelper.ui.OrganizeUndoVault
import org.junit.Assert.assertTrue
import com.example.qqaihelper.agent.DefaultAgentPermission
import com.example.qqaihelper.agent.PythonEventReader
import com.example.qqaihelper.agent.PythonItemReader
import com.example.qqaihelper.agent.PythonRunner
import com.example.qqaihelper.agent.TermuxPythonRunner
import com.example.qqaihelper.data.AppGraph
import com.example.qqaihelper.data.Clock
import com.example.qqaihelper.data.ScheduleDbHelper
import com.example.qqaihelper.tools.BuiltInOrganizerScripts
import com.example.qqaihelper.ui.OrganizeProposalTools
import java.io.File
import java.nio.file.Files
import java.time.Instant
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class OrganizerReadCpythonSpikeTest {
    @Test fun realPythonReadersMatchKotlinAcrossCalendarBoundaries() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val cutoff = "2026-12-07T00:00:00.000Z"
        val future = "2027-01-01T00:00:00.000Z"
        val past = "2026-12-06T23:59:59.999Z"
        context.deleteDatabase(ScheduleDbHelper.DATABASE_NAME)
        val root = Files.createTempDirectory(context.noBackupFilesDir.toPath(), "organizer-read-spike-").toFile()
        val graph = AppGraph(context, object : Clock {
            override fun now() = Instant.parse(cutoff).toEpochMilli()
        })
        try {
            val db = graph.helper.writableDatabase
            db.execSQL("INSERT INTO event(id,title,status,created_at) VALUES(1,'Travel','active',?),(2,'Older','archived',?)",
                arrayOf(past, past))
            db.execSQL(
                """INSERT INTO item(id,event_id,title,type,due,next_occurrence,done,deleted_at,merged_into,created_at)
                    VALUES (1,1,'Boundary','task',?,NULL,0,NULL,NULL,?),
                           (2,NULL,'Recurring','schedule',?,?,0,NULL,NULL,?),
                           (3,2,'Archived','memo',?,NULL,0,NULL,NULL,?),
                           (4,1,'Done','task',?,NULL,1,NULL,NULL,?),
                           (5,NULL,'Expired','task',?,NULL,0,NULL,NULL,?),
                           (6,NULL,'Deleted','memo',?,NULL,0,?,NULL,?),
                           (7,1,'Merged','memo',?,NULL,0,NULL,1,?)""",
                arrayOf(cutoff, past, past, future, past, future, past, future, past, past, past, future, past, past, future, past)
            )
            val native = File(context.applicationInfo.nativeLibraryDir)
            val home = root.resolve("home")
            val stdlib = home.resolve("lib/python314.zip")
            check(stdlib.parentFile!!.mkdirs())
            fun copy(asset: String, target: File) {
                context.assets.open(asset).use { input -> target.outputStream().use { input.copyTo(it) } }
            }
            copy("task33-python314.zip", stdlib)
            val modules = home.resolve("lib/python3.14/lib-dynload")
            check(modules.mkdirs())
            for (name in listOf("zlib", "math", "_sqlite3", "_struct", "binascii", "_bisect", "_random",
                "_md5", "_sha1", "_sha2", "_sha3", "_blake2", "select", "_socket", "unicodedata")) {
                val installed = native.resolve("libtask33_${name}_spike.so")
                check(installed.isFile)
                Files.createSymbolicLink(modules.resolve("$name.so").toPath(), installed.toPath())
            }
            val scripts = BuiltInOrganizerScripts(root.resolve("scripts"), context.assets).install()
                .associateBy(File::getName)
            val listEvents = scripts.getValue("organize_list_events.py")
            val listItems = scripts.getValue("organize_list_items.py")
            val effectiveItems = scripts.getValue("organize_effective_items.py")
            val createEvent = scripts.getValue("organize_create_event.py")
            val runtime = TermuxPythonRunner(native.resolve("libtask33_python_spike.so"), home, stdlib, scripts.values)
            val unlistedScript = root.resolve("unlisted.py").apply { writeText("print('unexpected')") }
            assertEquals(com.example.qqaihelper.agent.PythonResult.Unavailable,
                runtime.run(listOf("python3", unlistedScript.absolutePath), 5_000))
            val called = mutableListOf<String>()
            val runner = object : PythonRunner {
                override suspend fun run(argv: List<String>, timeoutMs: Long) =
                    runtime.run(argv, timeoutMs).also { result ->
                        called.add(argv[1])
                        check(result is com.example.qqaihelper.agent.PythonResult.Completed && result.exitCode == 0 &&
                            JSONObject(result.stdout).optBoolean("ok")) { "Fixture script ${File(argv[1]).name}: $result" }
                    }
            }
            val database = context.getDatabasePath(ScheduleDbHelper.DATABASE_NAME)
            val kotlin = OrganizeProposalTools(graph, DefaultAgentPermission())
            val python = OrganizeProposalTools(graph, DefaultAgentPermission(),
                pythonEventReader = PythonEventReader(listEvents, database, runner),
                pythonItemReader = PythonItemReader(listItems, effectiveItems, database, runner))

            suspend fun compare(name: String, args: JSONObject, key: String): List<Long> {
                val expected = kotlin.dispatch("read", name, args).getJSONArray(key)
                val actual = python.dispatch("read", name, args).getJSONArray(key)
                assertEquals(name, expected.length(), actual.length())
                return (0 until actual.length()).map { index ->
                    val expectedRow = expected.getJSONObject(index)
                    val actualRow = actual.getJSONObject(index)
                    assertEquals(expectedRow.keys().asSequence().toSet(), actualRow.keys().asSequence().toSet())
                    fun jsonValue(value: Any): Any = if (value is Int) value.toLong() else value
                    for (field in expectedRow.keys()) {
                        assertEquals("$name[$index].$field", jsonValue(expectedRow.get(field)), jsonValue(actualRow.get(field)))
                    }
                    actualRow.getLong("id")
                }
            }
            assertEquals(listOf(1L, 2L), compare("list_events", JSONObject(), "events"))
            assertEquals(listOf(5L), compare("list_items", JSONObject("""{"event_id":null,"type":"task","done":false}"""), "items"))
            assertEquals(listOf(4L), compare("list_items", JSONObject("""{"event_id":1,"done":true}"""), "items"))
            assertEquals(listOf(1L, 2L), compare("query_effective_items", JSONObject(), "items"))
            assertEquals(listOf(listEvents, listItems, listItems, effectiveItems).map { it.absolutePath }, called)

            val workers = Configuration.Builder().setWorkerFactory(object : WorkerFactory() {
                override fun createWorker(
                    appContext: android.content.Context,
                    workerClassName: String,
                    workerParameters: WorkerParameters
                ): ListenableWorker? {
                    // Maintenance uses the device clock, not the graph's fixed test clock.
                    if (workerClassName != MaintenanceWorker::class.java.name) return null
                    return object : CoroutineWorker(appContext, workerParameters) {
                        override suspend fun doWork(): Result = Result.success()
                    }
                }
            }).build()
            WorkManagerTestInitHelper.initializeTestWorkManager(context, workers)
            val expectedTitle = "Review Boundary"
            var rounds = 0
            val flow = OrganizeController(graph, object : LlmClient {
                override suspend fun complete(system: String, user: String, timeoutMs: Long): String {
                    return when (++rounds) {
                        1 -> """{"tool":"query_effective_items","args":{}}"""
                        2 -> {
                            val items = JSONObject(user).getJSONArray("observations").getJSONObject(0)
                                .getJSONObject("result").getJSONArray("items")
                            assertEquals(2, items.length())
                            val boundary = (0 until items.length()).map(items::getJSONObject)
                                .single { it.getLong("id") == 1L }
                            val title = "Review ${boundary.getString("title")}"
                            JSONObject().put("tool", "create_event")
                                .put("args", JSONObject().put("title", title)).toString()
                        }
                        3 -> """{"final":"preview-ready"}"""
                        else -> error("Unexpected model round")
                    }
                }
            }, OrganizeUndoVault(root.resolve("undo")),
                pythonCreateEvent = PythonCreateEventTool(createEvent, runner),
                pythonEventReader = PythonEventReader(listEvents, database, runner),
                pythonItemReader = PythonItemReader(listItems, effectiveItems, database, runner))
            val before = graph.events.listWithSummary()
            val preview = flow.propose("Create a follow-up event from the earliest effective item")
            assertEquals(3, rounds)
            assertEquals(listOf(effectiveItems.absolutePath, createEvent.absolutePath), called.takeLast(2))
            assertTrue(preview.changes.single().description.contains(expectedTitle))
            assertEquals(before, graph.events.listWithSummary())
            assertEquals(ChangeTransactionStore.Status.APPLIED, flow.apply(preview).status)
            assertEquals(1, graph.events.listWithSummary().count { it.title == expectedTitle })
            assertEquals(ChangeTransactionStore.Status.ROLLED_BACK, flow.undo(preview.id).status)
            assertEquals(before, graph.events.listWithSummary())
        } finally {
            graph.close()
            root.deleteRecursively()
            context.deleteDatabase(ScheduleDbHelper.DATABASE_NAME)
        }
    }
}
