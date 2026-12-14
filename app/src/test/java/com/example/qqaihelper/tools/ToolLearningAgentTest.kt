package com.example.qqaihelper.tools

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.qqaihelper.ai.LlmClient
import com.example.qqaihelper.data.ScheduleDbHelper
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ToolLearningAgentTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private lateinit var helper: ScheduleDbHelper
    private lateinit var directory: File
    private lateinit var repository: ToolRepository

    @Before fun setUp() {
        context.deleteDatabase(ScheduleDbHelper.DATABASE_NAME)
        helper = ScheduleDbHelper(context)
        directory = File(context.noBackupFilesDir, "tool-learning-test").apply { deleteRecursively(); mkdirs() }
        repository = ToolRepository(helper, directory)
    }

    @After fun tearDown() {
        helper.close()
        context.deleteDatabase(ScheduleDbHelper.DATABASE_NAME)
        directory.deleteRecursively()
    }

    @Test fun `unknown format proposal is stored pending and source is never executed`() = runBlocking {
        var calls = 0
        var prompt = ""
        val client = object : LlmClient {
            override suspend fun complete(system: String, user: String, timeoutMs: Long): String {
                calls++
                prompt = user
                assertTrue(system.contains("80 UTF-8 bytes") && system.contains("160 UTF-8 bytes"))
                val example = org.json.JSONObject(system.lineSequence().last())
                assertTrue(example.getString("source").contains('\n'))
                assertTrue(example.getString("source").contains("sys.argv[1]"))
                assertEquals("course", example.getJSONArray("extensions").getString(0))
                assertEquals(setOf("name", "extensions", "description", "source"), example.keys().asSequence().toSet())
                return """{"name":"Course reader","extensions":["course"],"description":"Read course schedules","source":"# generated; must remain data"}"""
            }
        }
        val agent = ToolLearningAgent(repository, client) { true }

        val draft = agent.propose(".COURSE", "A timetable export with weekly meetings")
        val persisted = requireNotNull(repository.get(draft.tool.id))

        assertEquals(1, calls)
        assertTrue(prompt.contains("course"))
        assertTrue(prompt.contains("A timetable export with weekly meetings"))
        assertEquals(ToolRepository.STATUS_PENDING, persisted.status)
        assertEquals(listOf("course"), persisted.extensions)
        assertEquals(File(directory, "${persisted.id}.py").canonicalPath, persisted.scriptPath)
        assertEquals("# generated; must remain data", File(persisted.scriptPath).readText())
        assertEquals(0, persisted.useCount)
        assertEquals(0, persisted.successCount)
        assertFalse(persisted.builtin)
    }

    @Test fun `disabling tools while the model responds prevents persisting its proposal`() = runBlocking {
        var enabled = true
        val client = object : LlmClient {
            override suspend fun complete(system: String, user: String, timeoutMs: Long): String {
                assertEquals(120_000L, timeoutMs)
                enabled = false
                return """{"name":"Course reader","extensions":["course"],"description":"Read course schedules","source":"# generated"}"""
            }
        }
        val agent = ToolLearningAgent(repository, client) { enabled }

        assertThrows(IllegalStateException::class.java) {
            runBlocking { agent.propose("course", "A timetable export") }
        }
        assertTrue(repository.listByLru().isEmpty())
        assertTrue(directory.listFiles().orEmpty().isEmpty())
    }

    @Test fun `malformed or oversized generated proposals never create a pending record`() = runBlocking {
        val responses = listOf(
            """{"name":"Course reader","extensions":["other"],"description":"Read courses","source":"# code"}""",
            """{"name":"Course reader","extensions":["course"],"description":"Read courses","source":"# code","extra":true}""",
            """{"name":"Course reader","extensions":["course"],"description":"Read courses","source":"${"x".repeat(ToolRepository.MAX_REVIEW_SOURCE_BYTES + 1)}"}""",
        )
        responses.forEach { response ->
            val agent = ToolLearningAgent(repository, object : LlmClient {
                override suspend fun complete(system: String, user: String, timeoutMs: Long) = response
            }) { true }
            assertThrows(IllegalArgumentException::class.java) {
                runBlocking { agent.propose("course", "A timetable export") }
            }
        }
        assertTrue(repository.listByLru().isEmpty())
        assertTrue(directory.listFiles().orEmpty().isEmpty())
    }

    @Test fun `disabled tools reject learning before a model call`() = runBlocking {
        var calls = 0
        val client = object : LlmClient {
            override suspend fun complete(system: String, user: String, timeoutMs: Long): String {
                calls++
                error("must not call the model while disabled")
            }
        }
        val agent = ToolLearningAgent(repository, client) { false }

        assertThrows(IllegalStateException::class.java) {
            runBlocking { agent.propose("course", "A timetable export") }
        }
        assertEquals(0, calls)
        assertTrue(repository.listByLru().isEmpty())
    }
}
