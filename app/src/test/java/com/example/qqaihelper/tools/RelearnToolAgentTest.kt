package com.example.qqaihelper.tools

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.qqaihelper.ai.LlmClient
import com.example.qqaihelper.data.ScheduleDbHelper
import java.io.File
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class RelearnToolAgentTest {
    @get:Rule val temp = TemporaryFolder()
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val helper = ScheduleDbHelper(context)
    private val directory get() = temp.root
    private val repository by lazy { ToolRepository(helper, directory) }

    @After fun closeDatabase() {
        helper.close()
        context.deleteDatabase(ScheduleDbHelper.DATABASE_NAME)
    }

    @Test fun `relearning creates a distinct pending revision and keeps local history`() = runBlocking {
        val stale = staleTool()
        val sample = File(directory, "sample.txt").apply { writeText("local-only sample") }
        helper.writableDatabase.execSQL("UPDATE tool SET sample_path=? WHERE id=?", arrayOf(sample.path, stale.id))
        val agent = agent { system, user, timeout ->
            assertTrue(system.contains("80 UTF-8 bytes") && system.contains("160 UTF-8 bytes"))
            val example = JSONObject(system.lineSequence().last())
            assertTrue(example.getString("source").contains('\n'))
            assertTrue(example.getString("source").contains("sys.argv[1]"))
            assertEquals(setOf("name", "extensions", "description", "source"), example.keys().asSequence().toSet())
            assertEquals("txt", example.getJSONArray("extensions").getString(0))
            val request = JSONObject(user)
            assertEquals(120_000L, timeout)
            assertEquals("txt", request.getJSONArray("extensions").getString(0))
            assertEquals("sample_mismatch", request.getString("failure_reason"))
            assertEquals(OLD_SOURCE.toByteArray().size, request.getJSONObject("source_summary").getInt("bytes"))
            assertTrue(request.getJSONObject("source_summary").getString("sha256").matches(Regex("[0-9a-f]{64}")))
            assertFalse(user.contains(OLD_SOURCE))
            assertFalse(user.contains(stale.scriptPath))
            assertFalse(user.contains(sample.readText()))
            response()
        }

        val result = agent.relearn(stale.id, RelearnToolAgent.FailureReason.SAMPLE_MISMATCH)

        assertEquals(stale.id, result.previousToolId)
        assertNotEquals(stale.id, result.pendingTool.id)
        assertEquals(stale.id, result.pendingTool.predecessorId)
        assertEquals(stale.name, result.pendingTool.name)
        assertEquals(listOf(result.pendingTool, stale), repository.listByName(stale.name))
        assertNull(repository.approvalFor(result.pendingTool.id))
        assertEquals(ToolRepository.STATUS_PENDING, result.pendingTool.status)
        assertFalse(result.pendingTool.builtin)
        assertEquals(result.pendingTool, repository.get(result.pendingTool.id))
        assertEquals(NEW_SOURCE, File(result.pendingTool.scriptPath).readText())
        assertEquals(stale, repository.get(stale.id))
        assertEquals(OLD_SOURCE, File(stale.scriptPath).readText())
        assertEquals("local-only sample", sample.readText())
        helper.readableDatabase.rawQuery("SELECT sample_path FROM tool WHERE id=?", arrayOf(stale.id.toString())).use {
            assertTrue(it.moveToFirst())
            assertEquals(sample.path, it.getString(0))
        }
        assertTrue(repository.catalogDescriptions().isEmpty())
    }

    @Test fun `malformed model response produces a controlled rejection without storing anything`() = runBlocking {
        val stale = staleTool()
        val agent = agent { _, _, _ -> response().dropLast(1) }

        val error = assertThrows(IllegalArgumentException::class.java) {
            runBlocking { agent.relearn(stale.id, RelearnToolAgent.FailureReason.SAMPLE_MISMATCH) }
        }

        assertEquals("Invalid generated tool proposal", error.message)
        assertEquals(listOf(stale), repository.listByLru())
    }

    @Test fun `normal and builtin tools are rejected but unknown stale third party tools can be relearned`() = runBlocking {
        val normal = repository.create("Plain text", listOf("txt"), "Read text", OLD_SOURCE, builtin = true)
        val builtinStale = repository.create("Built-in", listOf("bin"), "Other", OLD_SOURCE, builtin = true)
        repository.setStatus(builtinStale.id, ToolRepository.STATUS_STALE)
        val agent = agent { _, user, _ ->
            if ("course" in user) """{"name":"Course fixed","extensions":["course"],"description":"Parse course","source":"$NEW_SOURCE"}"""
            else error("Model should not be called")
        }
        for (id in listOf(normal.id, builtinStale.id)) {
            assertThrows(IllegalArgumentException::class.java) {
                runBlocking { agent.relearn(id, RelearnToolAgent.FailureReason.SAMPLE_MISMATCH) }
            }
        }
        val unknown = repository.create("Course", listOf("course"), "Parse course", OLD_SOURCE, builtin = false)
        forceLegacyToolStatusForTest(helper.writableDatabase, unknown.id, ToolRepository.STATUS_NORMAL)
        repeat(3) { repository.recordThirdPartyFailure(unknown.id, "execution_failed") }
        val replacement = agent.relearn(unknown.id, RelearnToolAgent.FailureReason.SAMPLE_MISMATCH).pendingTool
        assertEquals(listOf("course"), replacement.extensions)
        assertEquals(ToolRepository.STATUS_PENDING, replacement.status)
        assertEquals(4, repository.listByLru().size)
    }

    @Test fun `switch disabled during model request prevents saving a candidate`() {
        val stale = staleTool()
        var enabled = true
        val agent = agent(allowed = { enabled }) { _, _, _ ->
            enabled = false
            response()
        }
        assertThrows(IllegalStateException::class.java) {
            runBlocking { agent.relearn(stale.id, RelearnToolAgent.FailureReason.SAMPLE_MISMATCH) }
        }
        assertEquals(listOf(stale), repository.listByLru())
    }

    @Test fun `replacement may not broaden its extensions or request invocation`() {
        val stale = staleTool()
        val invalidResponses = listOf(
            response().replace("[\"txt\"]", "[\"txt\",\"sh\"]"),
            response().dropLast(1) + ",\"command\":\"conversion-only\"}",
        )
        for (invalidResponse in invalidResponses) {
            val agent = agent { _, _, _ -> invalidResponse }
            assertThrows(IllegalArgumentException::class.java) {
                runBlocking { agent.relearn(stale.id, RelearnToolAgent.FailureReason.SAMPLE_MISMATCH) }
            }
        }
        assertEquals(listOf(stale), repository.listByLru())
    }

    @Test fun `cancellation before proposal prevents saving`() {
        val stale = staleTool()
        val agent = agent { _, _, _ -> throw kotlinx.coroutines.CancellationException("Cancelled") }
        assertThrows(kotlinx.coroutines.CancellationException::class.java) {
            runBlocking { agent.relearn(stale.id, RelearnToolAgent.FailureReason.SAMPLE_MISMATCH) }
        }
        assertEquals(listOf(stale), repository.listByLru())
    }

    private fun staleTool(): ToolRepository.Tool {
        val tool = repository.create("Plain text", listOf("txt"), "Read text", OLD_SOURCE, builtin = false)
        forceLegacyToolStatusForTest(helper.writableDatabase, tool.id, ToolRepository.STATUS_NORMAL)
        repository.setStatus(tool.id, ToolRepository.STATUS_STALE)
        return checkNotNull(repository.get(tool.id))
    }

    private fun agent(
        allowed: () -> Boolean = { true },
        reply: suspend (String, String, Long) -> String,
    ) = RelearnToolAgent(repository, directory, object : LlmClient {
        override suspend fun complete(system: String, user: String, timeoutMs: Long) = reply(system, user, timeoutMs)
    }, allowed)

    private fun response() = """{"name":"Plain text fixed","extensions":["txt"],"description":"Read text","source":"$NEW_SOURCE"}"""

    private companion object {
        const val OLD_SOURCE = "# local-only old source"
        const val NEW_SOURCE = "# replacement source for review"
    }
}
