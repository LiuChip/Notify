package com.example.qqaihelper.spike

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.qqaihelper.agent.DefaultAgentPermission
import com.example.qqaihelper.agent.PythonEventReader
import com.example.qqaihelper.agent.PythonItemReader
import com.example.qqaihelper.agent.PythonRunner
import com.example.qqaihelper.agent.TermuxPythonRunner
import com.example.qqaihelper.data.AppGraph
import com.example.qqaihelper.data.Clock
import com.example.qqaihelper.data.ScheduleDbHelper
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
                "_md5", "_sha1", "_sha2", "_sha3", "_blake2", "select", "_socket")) {
                val installed = native.resolve("libtask33_${name}_spike.so")
                check(installed.isFile)
                Files.createSymbolicLink(modules.resolve("$name.so").toPath(), installed.toPath())
            }
            val scripts = listOf("organize_list_events.py", "organize_list_items.py", "organize_effective_items.py")
                .map { name -> root.resolve(name).also { copy("tools/$name", it) } }
            val runners = scripts.associate { script ->
                script.absolutePath to TermuxPythonRunner(native.resolve("libtask33_python_spike.so"), home, stdlib, script)
            }
            val called = mutableListOf<String>()
            val runner = object : PythonRunner {
                override suspend fun run(argv: List<String>, timeoutMs: Long) =
                    runners.getValue(argv[1]).run(argv, timeoutMs).also { result ->
                        called.add(argv[1])
                        check(result is com.example.qqaihelper.agent.PythonResult.Completed && result.exitCode == 0 &&
                            JSONObject(result.stdout).optBoolean("ok")) { "Fixture script ${File(argv[1]).name}: $result" }
                    }
            }
            val database = context.getDatabasePath(ScheduleDbHelper.DATABASE_NAME)
            val kotlin = OrganizeProposalTools(graph, DefaultAgentPermission())
            val python = OrganizeProposalTools(graph, DefaultAgentPermission(),
                pythonEventReader = PythonEventReader(scripts[0], database, runner),
                pythonItemReader = PythonItemReader(scripts[1], scripts[2], database, runner))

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
            assertEquals(listOf(scripts[0], scripts[1], scripts[1], scripts[2]).map { it.absolutePath }, called)
        } finally {
            graph.close()
            root.deleteRecursively()
            context.deleteDatabase(ScheduleDbHelper.DATABASE_NAME)
        }
    }
}
